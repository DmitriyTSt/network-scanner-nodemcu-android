package ru.dmitriyt.nodemcunetscanner.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import ru.dmitriyt.nodemcunetscanner.data.PortDetails
import ru.dmitriyt.nodemcunetscanner.protocol.BoardEvent
import ru.dmitriyt.nodemcunetscanner.protocol.Decoded
import ru.dmitriyt.nodemcunetscanner.protocol.Protocol
import ru.dmitriyt.nodemcunetscanner.protocol.ProtocolCodec
import ru.dmitriyt.nodemcunetscanner.protocol.bool
import ru.dmitriyt.nodemcunetscanner.protocol.double
import ru.dmitriyt.nodemcunetscanner.protocol.int
import ru.dmitriyt.nodemcunetscanner.protocol.string

/**
 * Владелец протокольного сеанса с платой: handshake, Wi-Fi, сканирование, отмена,
 * тайм-ауты и восстановление. Все изменения состояния выполняются в [scope]
 * (однопоточный диспетчер), поэтому синхронизация не требуется.
 *
 * ID запросов имеют вид `c-<сеанс>-<номер>`: события с ID прошлого сеанса
 * (до reconnect) не принимаются как актуальные.
 */
class BoardSession(
    private val scope: CoroutineScope,
    private val timeouts: Timeouts = Timeouts(),
    private val appVersion: String = "0.1.0",
    private val log: (String) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    data class Timeouts(
        val handshakeMs: Long = 2_000,
        val handshakeAttempts: Int = 3,
        val shortRequestMs: Long = 3_000,
        /** Тишина во время длительной операции (heartbeat раз в 2 с). */
        val silenceMs: Long = 6_000,
    )

    private sealed interface Operation {
        val id: String

        data class WifiConnect(override val id: String, val ssid: String) : Operation
        data class Scan(override val id: String) : Operation
        data class WifiScan(override val id: String) : Operation
        data class Ping(override val id: String) : Operation
        data class Ports(override val id: String) : Operation
    }

    /** Ход скана портов для записи в историю (PortRecorder). */
    sealed interface PortEvent {
        val requestId: String

        data class Started(
            override val requestId: String,
            val deviceId: Long,
            val ip: String,
            val profile: PortProfile,
            val from: Int,
            val to: Int,
            val at: Long,
        ) : PortEvent
        data class Open(override val requestId: String, val port: Int, val serviceGuess: String?, val at: Long) : PortEvent
        data class Info(override val requestId: String, val port: Int, val details: PortDetails, val at: Long) : PortEvent
        data class Finished(
            override val requestId: String,
            val status: PortScanStatus,
            val counts: PortCounts?,
            val failureCode: String?,
            val at: Long,
            /** Проверено портов: из итога платы, а при локальном обрыве (USB, тишина) — из последнего progress. */
            val checked: Int? = counts?.checked,
        ) : PortEvent
    }

    /** Ход сканирования для записи в историю (ScanRecorder). Не теряется: канал без ограничения. */
    sealed interface ScanEvent {
        val requestId: String

        data class Started(
            override val requestId: String,
            val ssid: String,
            val subnet: String,
            val gateway: String?,
            val mode: ScanMode,
            val at: Long,
        ) : ScanEvent
        data class Device(
            override val requestId: String,
            val mac: String?,
            val ip: String,
            val rttMs: Double?,
            val at: Long,
        ) : ScanEvent
        /** Имена и метаданные узла из одного источника (`device_info`, кроме чистого RTT). */
        data class Info(
            override val requestId: String,
            val mac: String?,
            val ip: String,
            val source: String,
            val fields: JsonObject,
            val at: Long,
        ) : ScanEvent
        data class Finished(override val requestId: String, val status: ScanStatus, val failureCode: String?, val at: Long) : ScanEvent
    }

    private val scanChannel = Channel<ScanEvent>(Channel.UNLIMITED)
    val scanEvents: Flow<ScanEvent> = scanChannel.receiveAsFlow()

    private val portChannel = Channel<PortEvent>(Channel.UNLIMITED)
    val portEvents: Flow<PortEvent> = portChannel.receiveAsFlow()

    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private var link: BoardLink? = null
    private var generation = 0
    private var seq = 0
    private var handshakeDone = false
    private var readerJob: Job? = null
    private var handshakeJob: Job? = null
    private var watchdog: Job? = null
    private var op: Operation? = null
    private val pending = HashMap<String, CompletableDeferred<BoardEvent>>()

    // ---- USB-события от транспорта ------------------------------------------------

    fun onNoDevice() {
        if (link != null) return
        _state.update { it.copy(phase = Phase.NO_USB) }
    }

    fun onPermissionRequired() {
        if (link != null) return
        _state.update { it.copy(phase = Phase.USB_PERMISSION, usbProblem = null) }
    }

    fun onPermissionDenied() {
        _state.update { it.copy(phase = Phase.USB_PERMISSION, usbProblem = UsbProblem.PermissionDenied) }
    }

    fun onOpenFailed(detail: String) {
        _state.update { it.copy(phase = Phase.NO_USB, usbProblem = UsbProblem.OpenFailed(detail)) }
    }

    fun attach(newLink: BoardLink) {
        if (link != null) closeLink(problem = null)
        generation++
        seq = 0
        handshakeDone = false
        link = newLink
        val gen = generation
        _state.update {
            it.copy(
                phase = Phase.HANDSHAKE,
                usbProblem = null,
                board = null,
                wifi = null,
                wifiProblem = null,
                connectingSsid = null,
            )
        }
        log("USB session $gen opened")
        readerJob = scope.launch {
            try {
                newLink.frames.collect { onFrame(gen, it) }
                if (gen == generation) closeLink(UsbProblem.Disconnected)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("USB read failed: ${e.message}")
                if (gen == generation) closeLink(UsbProblem.Disconnected)
            }
        }
        startHandshake()
    }

    /** Плата отключена от USB (detach). */
    fun detach() {
        if (link == null) {
            _state.update { it.copy(phase = Phase.NO_USB) }
            return
        }
        closeLink(UsbProblem.Disconnected)
    }

    // ---- Команды пользователя ------------------------------------------------------

    fun retryHandshake() {
        if (link != null && op == null) startHandshake()
    }

    /** Поиск сетей платой. Не меняет фазу; занимает плату как длительная операция. */
    fun scanWifi(): Boolean {
        val phase = _state.value.phase
        if (op != null || (phase != Phase.WIFI_PROFILE_REQUIRED && phase != Phase.READY)) return false
        val id = nextId()
        op = Operation.WifiScan(id)
        _state.update { it.copy(wifiScan = WifiScanState(WifiScanStatus.RUNNING)) }
        kickWatchdog()
        sendAsync(ProtocolCodec.encodeCommand("wifi_scan", id))
        return true
    }

    fun connectWifi(ssid: String, password: String): Boolean {
        preemptWifiScan()
        val phase = _state.value.phase
        if (op != null || (phase != Phase.WIFI_PROFILE_REQUIRED && phase != Phase.READY)) return false
        val id = nextId()
        op = Operation.WifiConnect(id, ssid)
        _state.update {
            it.copy(
                phase = Phase.WIFI_CONNECTING,
                wifi = null,
                wifiProblem = null,
                connectingSsid = ssid,
            )
        }
        kickWatchdog()
        val data = buildJsonObject {
            put("ssid", ssid)
            put("password", password)
        }
        sendAsync(ProtocolCodec.encodeCommand("wifi_connect", id, data))
        return true
    }

    /**
     * Скан текущей сети. Полный режим требует `scan_full`; [hints] передаются, только
     * если плата поддерживает `scan_hints` (не больше [MAX_HINTS]).
     */
    fun startScan(mode: ScanMode = ScanMode.QUICK, hints: List<ScanHint> = emptyList()): Boolean {
        preemptWifiScan()
        val wifi = _state.value.wifi
        val board = _state.value.board
        if (op != null || _state.value.phase != Phase.READY || wifi == null) return false
        if (mode == ScanMode.FULL && board?.canFullScan != true) return false
        val id = nextId()
        op = Operation.Scan(id)
        scanChannel.trySend(ScanEvent.Started(id, wifi.ssid, wifi.subnet, wifi.gateway.ifEmpty { null }, mode, now()))
        _state.update {
            it.copy(
                phase = Phase.SCANNING,
                scan = ScanState(
                    requestId = id,
                    ssid = wifi.ssid,
                    subnet = wifi.subnet,
                    status = ScanStatus.RUNNING,
                    stage = null,
                    completed = null,
                    total = null,
                    devices = emptyList(),
                    mode = mode,
                ),
            )
        }
        kickWatchdog()
        val data = buildJsonObject {
            put("mode", mode.wire)
            if (mode == ScanMode.FULL && board?.canHints == true && hints.isNotEmpty()) {
                put(
                    "hints",
                    JsonArray(
                        hints.take(MAX_HINTS).map { h ->
                            buildJsonObject {
                                put("ip", h.ip)
                                h.mac?.let { put("mac", it) }
                            }
                        },
                    ),
                )
            }
        }
        sendAsync(ProtocolCodec.encodeCommand("scan_start", id, data))
        return true
    }

    /** Фиксированный ping из карточки устройства: 4 пакета, интервал 1 с, тайм-аут 1 с. */
    fun startPing(ip: String): Boolean {
        preemptWifiScan()
        val s = _state.value
        if (op != null || s.phase != Phase.READY || s.board?.canPing != true) return false
        val id = nextId()
        op = Operation.Ping(id)
        _state.update {
            it.copy(phase = Phase.PINGING, ping = PingState(requestId = id, ip = ip, status = PingStatus.RUNNING, count = PING_COUNT))
        }
        kickWatchdog()
        val data = buildJsonObject {
            put("ip", ip)
            put("count", PING_COUNT)
            put("interval_ms", PING_INTERVAL_MS)
            put("timeout_ms", PING_TIMEOUT_MS)
        }
        sendAsync(ProtocolCodec.encodeCommand("ping_start", id, data))
        return true
    }

    /**
     * TCP-скан портов устройства [deviceId]. [mac] помогает плате разбудить спящий узел адресным ARP.
     * Для [PortProfile.RANGE] нужны 1 ≤ [from] ≤ [to] ≤ 65535.
     */
    fun startPortScan(
        deviceId: Long,
        ip: String,
        mac: String?,
        profile: PortProfile,
        from: Int = 1,
        to: Int = 65535,
    ): Boolean {
        preemptWifiScan()
        val s = _state.value
        if (op != null || s.phase != Phase.READY || s.board?.canScanPorts != true) return false
        if (profile == PortProfile.RANGE && (from !in 1..65535 || to !in 1..65535 || from > to)) return false
        val (lo, hi) = when (profile) {
            PortProfile.RANGE -> from to to
            PortProfile.ALL -> 1 to 65535
            PortProfile.POPULAR -> 0 to 0
        }
        val id = nextId()
        op = Operation.Ports(id)
        val at = now()
        portChannel.trySend(PortEvent.Started(id, deviceId, ip, profile, lo, hi, at))
        _state.update {
            it.copy(
                phase = Phase.PORT_SCANNING,
                ports = PortScanState(
                    requestId = id,
                    deviceId = deviceId,
                    ip = ip,
                    profile = profile,
                    from = lo,
                    to = hi,
                    status = PortScanStatus.RUNNING,
                    startedAt = at,
                ),
            )
        }
        kickWatchdog()
        val data = buildJsonObject {
            put("ip", ip)
            put("profile", profile.wire)
            if (profile == PortProfile.RANGE) {
                put("from", from)
                put("to", to)
            }
            mac?.let { put("mac", it) }
        }
        sendAsync(ProtocolCodec.encodeCommand("ports_start", id, data))
        return true
    }

    /** Уход с карточки: идущий ping отменяется, результат больше не нужен. */
    fun dismissPing() {
        if (op is Operation.Ping) cancelOperation()
        _state.update { it.copy(ping = null) }
    }

    fun cancelOperation() {
        val current = op ?: return
        if (current is Operation.Scan) {
            _state.update { s -> s.copy(scan = s.scan?.copy(cancelRequested = true)) }
        }
        if (current is Operation.Ping) {
            _state.update { s -> s.copy(ping = s.ping?.copy(cancelRequested = true)) }
        }
        if (current is Operation.Ports) {
            _state.update { s -> s.copy(ports = s.ports?.copy(cancelRequested = true)) }
        }
        val target = buildJsonObject { put("target_id", current.id) }
        scope.launch {
            val reply = request("cancel", target, timeouts.shortRequestMs)
            if (reply is BoardEvent.Error) log("cancel rejected: ${reply.code}")
        }
    }

    // ---- Внутреннее ----------------------------------------------------------------

    /**
     * Поиск сетей не должен мешать подключению или сканированию: отменяем его.
     * Плата обрабатывает команды по порядку, поэтому cancel успевает до следующей команды.
     */
    private fun preemptWifiScan() {
        val current = op as? Operation.WifiScan ?: return
        finishOp()
        _state.update { s -> s.copy(wifiScan = s.wifiScan?.copy(status = WifiScanStatus.DONE)) }
        val target = buildJsonObject { put("target_id", current.id) }
        sendAsync(ProtocolCodec.encodeCommand("cancel", nextId(), target))
    }

    private fun nextId(): String = "c-%d-%06d".format(generation, ++seq)

    private fun startHandshake() {
        handshakeJob?.cancel()
        handshakeDone = false
        val gen = generation
        _state.update { it.copy(phase = Phase.HANDSHAKE) }
        handshakeJob = scope.launch {
            val hello = buildJsonObject {
                put("protocol", Protocol.VERSION)
                put("app", appVersion)
            }
            repeat(timeouts.handshakeAttempts) {
                val reply = request("hello", hello, timeouts.handshakeMs)
                if (gen != generation) return@launch
                when (reply) {
                    is BoardEvent.Result -> {
                        onHelloResult(reply.data)
                        return@launch
                    }
                    is BoardEvent.Error -> if (reply.code == "PROTOCOL_MISMATCH") {
                        _state.update { it.copy(usbProblem = UsbProblem.ProtocolMismatch(null)) }
                        return@launch
                    }
                    else -> Unit
                }
            }
            _state.update { it.copy(usbProblem = UsbProblem.NoResponse) }
        }
    }

    private suspend fun onHelloResult(data: JsonObject) {
        val protocol = data.int("protocol") ?: 0
        val firmware = data.string("firmware") ?: "?"
        if (protocol < Protocol.VERSION) {
            _state.update { it.copy(usbProblem = UsbProblem.ProtocolMismatch(firmware)) }
            return
        }
        handshakeDone = true
        val caps = (data["capabilities"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.toSet()
            ?: emptySet()
        val board = BoardInfo(firmware, protocol, data.string("board") ?: "?", data.string("mac"), caps)
        // Предупреждения о перезагрузке/тайм-ауте остаются видимыми после восстановления связи:
        // это важный сигнал о нестабильном питании или кабеле.
        _state.update {
            val keep = it.usbProblem.takeIf { p -> p is UsbProblem.BoardRebooted || p is UsbProblem.Timeout }
            it.copy(board = board, usbProblem = keep)
        }
        val status = request("wifi_status", JsonObject(emptyMap()), timeouts.shortRequestMs)
        if (status !is BoardEvent.Result) {
            _state.update { it.copy(usbProblem = UsbProblem.NoResponse) }
            return
        }
        val wifi = if (status.data.bool("connected") == true) parseWifi(status.data) else null
        _state.update {
            it.copy(
                phase = if (wifi != null) Phase.READY else Phase.WIFI_PROFILE_REQUIRED,
                wifi = wifi,
            )
        }
    }

    private suspend fun request(name: String, data: JsonObject, timeoutMs: Long): BoardEvent? {
        val l = link ?: return null
        val id = nextId()
        val deferred = CompletableDeferred<BoardEvent>()
        pending[id] = deferred
        return try {
            val line = ProtocolCodec.encodeCommand(name, id, data)
            log(">> " + ProtocolCodec.redact(line))
            l.send(line)
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("send failed: ${e.message}")
            null
        } finally {
            pending.remove(id)
        }
    }

    private fun sendAsync(line: String) {
        val l = link ?: return
        log(">> " + ProtocolCodec.redact(line))
        scope.launch {
            try {
                l.send(line)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("send failed: ${e.message}")
            }
        }
    }

    private fun onFrame(gen: Int, frame: LinkFrame) {
        if (gen != generation) return
        val line = when (frame) {
            LinkFrame.Overflow -> {
                log("<< line exceeded ${Protocol.MAX_LINE_BYTES} bytes, dropped")
                return
            }
            is LinkFrame.Line -> frame.text
        }
        when (val decoded = ProtocolCodec.decode(line)) {
            is Decoded.Noise -> log("~~ non-JSON line ignored (${decoded.line.length} chars)")
            is Decoded.Invalid -> {
                log("<< invalid: ${decoded.reason}")
                if (decoded.protocolMismatch && !handshakeDone) {
                    handshakeJob?.cancel()
                    _state.update { it.copy(usbProblem = UsbProblem.ProtocolMismatch(null)) }
                }
            }
            is Decoded.Event -> {
                log("<< " + ProtocolCodec.redact(line))
                route(decoded.event)
            }
        }
    }

    private fun route(ev: BoardEvent) {
        when (ev) {
            is BoardEvent.Boot -> {
                if (handshakeDone || op != null) onBoardRebooted()
                return
            }
            BoardEvent.WifiLost -> {
                onWifiLost()
                return
            }
            else -> Unit
        }
        val id = ev.id ?: return
        pending[id]?.let {
            it.complete(ev)
            return
        }
        val current = op
        if (current != null && current.id == id) {
            kickWatchdog()
            when (current) {
                is Operation.WifiConnect -> onWifiEvent(ev)
                is Operation.Scan -> onScanEvent(ev)
                is Operation.WifiScan -> onWifiScanEvent(ev)
                is Operation.Ping -> onPingEvent(ev)
                is Operation.Ports -> onPortsEvent(ev)
            }
        }
        // Иначе — устаревший ID (прошлый сеанс/операция): игнорируем.
    }

    private fun onWifiEvent(ev: BoardEvent) {
        when (ev) {
            is BoardEvent.Done -> {
                finishOp()
                _state.update {
                    it.copy(
                        phase = Phase.READY,
                        wifi = parseWifi(ev.data),
                        wifiProblem = null,
                        connectingSsid = null,
                    )
                }
            }
            is BoardEvent.Error -> {
                finishOp()
                _state.update {
                    it.copy(
                        phase = Phase.WIFI_PROFILE_REQUIRED,
                        wifiProblem = WifiProblem(ev.code, ev.message),
                        connectingSsid = null,
                    )
                }
            }
            is BoardEvent.Cancelled -> {
                finishOp()
                _state.update { it.copy(phase = Phase.WIFI_PROFILE_REQUIRED, connectingSsid = null) }
            }
            else -> Unit
        }
    }

    private fun onWifiScanEvent(ev: BoardEvent) {
        when (ev) {
            is BoardEvent.WifiNetwork -> updateWifiScan { it.copy(networks = mergeNetwork(it.networks, ev)) }
            is BoardEvent.Done, is BoardEvent.Cancelled -> {
                finishOp()
                updateWifiScan { it.copy(status = WifiScanStatus.DONE) }
            }
            is BoardEvent.Error -> {
                finishOp()
                val status = if (ev.code == "INVALID_COMMAND") WifiScanStatus.UNSUPPORTED else WifiScanStatus.FAILED
                updateWifiScan { it.copy(status = status, errorCode = ev.code) }
            }
            else -> Unit
        }
    }

    private fun mergeNetwork(list: List<VisibleNetwork>, ev: BoardEvent.WifiNetwork): List<VisibleNetwork> {
        val existing = list.firstOrNull { it.ssid == ev.ssid }
        if (existing != null && existing.rssi >= ev.rssi) return list
        val updated = list.filterNot { it.ssid == ev.ssid } + VisibleNetwork(ev.ssid, ev.rssi, ev.channel, ev.auth)
        return updated.sortedByDescending { it.rssi }
    }

    private fun onScanEvent(ev: BoardEvent) {
        when (ev) {
            is BoardEvent.Progress -> updateScan {
                it.copy(stage = ev.stage, completed = ev.completed, total = ev.total, pass = ev.pass, passes = ev.passes)
            }
            is BoardEvent.DeviceFound -> {
                updateScan { it.copy(devices = DeviceMerger.found(it.devices, ev)) }
                emitScan { ScanEvent.Device(it, ev.mac, ev.ip, ev.rttMs, now()) }
            }
            is BoardEvent.DeviceInfo -> {
                updateScan { it.copy(devices = DeviceMerger.info(it.devices, ev)) }
                val rtt = ev.fields.double("rtt_ms")
                if (ev.fields.keys.any { it != "rtt_ms" }) {
                    emitScan { ScanEvent.Info(it, ev.mac, ev.ip, ev.source, ev.fields, now()) }
                }
                if (rtt != null || ev.fields.isEmpty()) emitScan { ScanEvent.Device(it, ev.mac, ev.ip, rtt, now()) }
            }
            is BoardEvent.Done -> {
                finishOp()
                updateScan { it.copy(status = ScanStatus.DONE, reportedDevices = ev.data.int("devices")) }
                emitScan { ScanEvent.Finished(it, ScanStatus.DONE, null, now()) }
                _state.update { it.copy(phase = Phase.READY) }
            }
            is BoardEvent.Cancelled -> {
                finishOp()
                updateScan { it.copy(status = ScanStatus.CANCELLED) }
                emitScan { ScanEvent.Finished(it, ScanStatus.CANCELLED, null, now()) }
                _state.update { it.copy(phase = Phase.READY) }
            }
            is BoardEvent.Error -> {
                finishOp()
                updateScan { it.copy(status = ScanStatus.FAILED, failureCode = ev.code, failureMessage = ev.message) }
                emitScan { ScanEvent.Finished(it, ScanStatus.FAILED, ev.code, now()) }
                if (ev.code == "WIFI_LOST") {
                    _state.update {
                        it.copy(
                            phase = Phase.WIFI_PROFILE_REQUIRED,
                            wifi = null,
                            wifiProblem = WifiProblem("WIFI_LOST", ev.message),
                        )
                    }
                } else {
                    _state.update { it.copy(phase = Phase.READY) }
                }
            }
            else -> Unit
        }
    }

    private fun onPingEvent(ev: BoardEvent) {
        when (ev) {
            is BoardEvent.PingSample -> updatePing { p ->
                val sample = PingSample(ev.seq, if (ev.status == "reply") ev.rttMs else null)
                p.copy(samples = (p.samples.filterNot { it.seq == ev.seq } + sample).sortedBy { it.seq })
            }
            is BoardEvent.Done -> {
                finishOp()
                val d = ev.data
                val summary = PingSummary(
                    sent = d.int("sent") ?: 0,
                    received = d.int("received") ?: 0,
                    lossPercent = d.int("loss_percent") ?: 0,
                    rttMinMs = d.double("rtt_min_ms"),
                    rttAvgMs = d.double("rtt_avg_ms"),
                    rttMaxMs = d.double("rtt_max_ms"),
                )
                updatePing { it.copy(status = PingStatus.DONE, summary = summary) }
                _state.update { it.copy(phase = Phase.READY) }
            }
            is BoardEvent.Cancelled -> {
                finishOp()
                updatePing { it.copy(status = PingStatus.CANCELLED) }
                _state.update { it.copy(phase = Phase.READY) }
            }
            is BoardEvent.Error -> {
                finishOp()
                updatePing { it.copy(status = PingStatus.FAILED, failureCode = ev.code, failureMessage = ev.message) }
                if (ev.code == "WIFI_LOST") {
                    _state.update {
                        it.copy(
                            phase = Phase.WIFI_PROFILE_REQUIRED,
                            wifi = null,
                            wifiProblem = WifiProblem("WIFI_LOST", ev.message),
                        )
                    }
                } else {
                    _state.update { it.copy(phase = Phase.READY) }
                }
            }
            else -> Unit
        }
    }

    private fun onPortsEvent(ev: BoardEvent) {
        when (ev) {
            is BoardEvent.Progress -> updatePorts { it.copy(stage = ev.stage, completed = ev.completed, total = ev.total) }
            is BoardEvent.PortResult -> {
                if (ev.state == "open") {
                    updatePorts { p ->
                        if (p.open.any { it.port == ev.port }) p
                        else p.copy(open = (p.open + OpenPort(ev.port, ev.serviceGuess)).sortedBy { it.port })
                    }
                    emitPorts { PortEvent.Open(it, ev.port, ev.serviceGuess, now()) }
                } else {
                    updatePorts { it.copy(errorPorts = (it.errorPorts + ev.port).distinct().sorted()) }
                }
            }
            is BoardEvent.PortInfo -> {
                val details = PortDetails.parse(ev.source, ev.fields) ?: return
                updatePorts { p ->
                    p.copy(open = p.open.map { o -> if (o.port == ev.port) o.copy(details = o.details?.mergedWith(details) ?: details) else o })
                }
                emitPorts { PortEvent.Info(it, ev.port, details, now()) }
            }
            is BoardEvent.Done -> finishPorts(PortScanStatus.DONE, parseCounts(ev.data), null, null)
            is BoardEvent.Cancelled -> finishPorts(PortScanStatus.CANCELLED, parseCounts(ev.data), null, null)
            is BoardEvent.Error -> {
                finishPorts(PortScanStatus.FAILED, null, ev.code, ev.message)
                if (ev.code == "WIFI_LOST") {
                    _state.update {
                        it.copy(
                            phase = Phase.WIFI_PROFILE_REQUIRED,
                            wifi = null,
                            wifiProblem = WifiProblem("WIFI_LOST", ev.message),
                        )
                    }
                }
            }
            else -> Unit
        }
    }

    private fun finishPorts(status: PortScanStatus, counts: PortCounts?, code: String?, message: String?) {
        finishOp()
        updatePorts { it.copy(status = status, counts = counts ?: it.counts, failureCode = code, failureMessage = message) }
        val checked = counts?.checked ?: _state.value.ports?.takeIf { it.stage == "ports" }?.completed
        emitPorts { PortEvent.Finished(it, status, counts, code, now(), checked) }
        _state.update { if (it.phase == Phase.PORT_SCANNING) it.copy(phase = Phase.READY) else it }
    }

    private fun parseCounts(d: JsonObject): PortCounts? {
        val checked = d.int("checked") ?: return null
        return PortCounts(
            checked = checked,
            open = d.int("open") ?: 0,
            closed = d.int("closed") ?: 0,
            timeouts = d.int("timeouts") ?: 0,
            errors = d.int("errors") ?: 0,
        )
    }

    private fun onWifiLost() {
        _state.update {
            it.copy(
                wifi = null,
                wifiProblem = WifiProblem("WIFI_LOST", ""),
                // Активные скан и ping завершатся событием error WIFI_LOST от платы.
                phase = if (op is Operation.Scan || op is Operation.Ping || op is Operation.Ports) it.phase else Phase.WIFI_PROFILE_REQUIRED,
            )
        }
    }

    private fun onBoardRebooted() {
        log("board rebooted, repeating handshake")
        abortOp("BOARD_REBOOTED", "Плата перезагрузилась")
        _state.update { it.copy(usbProblem = UsbProblem.BoardRebooted, wifi = null, board = null) }
        startHandshake()
    }

    private fun onSilenceTimeout() {
        log("no events for ${timeouts.silenceMs} ms")
        abortOp("USB_TIMEOUT", "Плата не отвечает")
        _state.update { it.copy(usbProblem = UsbProblem.Timeout) }
        startHandshake()
    }

    /** Локально завершает активную операцию без ответа платы. */
    private fun abortOp(code: String, message: String) {
        val current = op ?: return
        finishOp()
        when (current) {
            is Operation.Scan -> {
                updateScan { it.copy(status = ScanStatus.FAILED, failureCode = code, failureMessage = message) }
                scanChannel.trySend(ScanEvent.Finished(current.id, ScanStatus.FAILED, code, now()))
            }
            is Operation.Ping -> updatePing {
                it.copy(status = PingStatus.FAILED, failureCode = code, failureMessage = message)
            }
            is Operation.Ports -> {
                updatePorts { it.copy(status = PortScanStatus.FAILED, failureCode = code, failureMessage = message) }
                val checked = _state.value.ports?.takeIf { it.stage == "ports" }?.completed
                portChannel.trySend(PortEvent.Finished(current.id, PortScanStatus.FAILED, null, code, now(), checked))
            }
            is Operation.WifiConnect -> _state.update { it.copy(connectingSsid = null) }
            is Operation.WifiScan -> updateWifiScan { it.copy(status = WifiScanStatus.FAILED, errorCode = code) }
        }
    }

    private fun closeLink(problem: UsbProblem?) {
        abortOp("USB_DISCONNECTED", "USB отключён")
        handshakeJob?.cancel()
        handshakeJob = null
        pending.values.forEach { it.cancel() }
        pending.clear()
        handshakeDone = false
        val l = link
        link = null
        generation++
        try {
            l?.close()
        } catch (e: Exception) {
            log("close failed: ${e.message}")
        }
        _state.update {
            it.copy(
                phase = Phase.NO_USB,
                usbProblem = problem,
                board = null,
                wifi = null,
                connectingSsid = null,
            )
        }
        val reader = readerJob
        readerJob = null
        reader?.cancel()
    }

    private fun finishOp() {
        op = null
        watchdog?.cancel()
        watchdog = null
    }

    private fun kickWatchdog() {
        watchdog?.cancel()
        watchdog = scope.launch {
            delay(timeouts.silenceMs)
            if (op != null) onSilenceTimeout()
        }
    }

    private inline fun updateWifiScan(crossinline f: (WifiScanState) -> WifiScanState) {
        _state.update { s -> s.copy(wifiScan = s.wifiScan?.let(f)) }
    }

    private inline fun updatePing(crossinline f: (PingState) -> PingState) {
        _state.update { s -> s.copy(ping = s.ping?.let(f)) }
    }

    private inline fun updatePorts(crossinline f: (PortScanState) -> PortScanState) {
        _state.update { s -> s.copy(ports = s.ports?.let(f)) }
    }

    private inline fun emitPorts(f: (String) -> PortEvent) {
        val id = (op as? Operation.Ports)?.id ?: _state.value.ports?.requestId ?: return
        portChannel.trySend(f(id))
    }

    private inline fun emitScan(f: (String) -> ScanEvent) {
        val current = op as? Operation.Scan ?: _state.value.scan?.requestId?.let { Operation.Scan(it) } ?: return
        scanChannel.trySend(f(current.id))
    }

    private inline fun updateScan(crossinline f: (ScanState) -> ScanState) {
        _state.update { s -> s.copy(scan = s.scan?.let(f)) }
    }

    private fun parseWifi(d: JsonObject): WifiInfo = WifiInfo(
        ssid = d.string("ssid") ?: "",
        ip = d.string("ip") ?: "",
        mask = d.string("mask") ?: "",
        gateway = d.string("gateway") ?: "",
        dns = (d["dns"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
        rssi = d.int("rssi"),
        bssid = d.string("bssid"),
        boardMac = d.string("mac"),
    )

    companion object {
        const val PING_COUNT = 4
        const val PING_INTERVAL_MS = 1000
        const val PING_TIMEOUT_MS = 1000
        const val MAX_HINTS = 32
    }
}
