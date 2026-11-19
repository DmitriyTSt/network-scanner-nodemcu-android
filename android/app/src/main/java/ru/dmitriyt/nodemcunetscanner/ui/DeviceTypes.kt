package ru.dmitriyt.nodemcunetscanner.ui

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import ru.dmitriyt.nodemcunetscanner.R

/**
 * Пользовательский тип устройства (фиксированный список). В Room хранится [name].
 * Этот же список использует автораспознавание (`assets/recognition_rules.json`).
 */
enum class DeviceType(@StringRes val label: Int, val icon: ImageVector) {
    ROUTER(R.string.type_router, TypeIcons.router),
    PHONE(R.string.type_phone, TypeIcons.phone),
    LAPTOP(R.string.type_laptop, TypeIcons.laptop),
    COMPUTER(R.string.type_computer, TypeIcons.computer),
    TABLET(R.string.type_tablet, TypeIcons.tablet),
    TV(R.string.type_tv, TypeIcons.tv),
    PRINTER(R.string.type_printer, TypeIcons.printer),
    CAMERA(R.string.type_camera, TypeIcons.camera),
    SMART_HOME(R.string.type_smart_home, TypeIcons.smartHome),
    CONSOLE(R.string.type_console, TypeIcons.console),
    NAS(R.string.type_nas, TypeIcons.nas),
    OTHER(R.string.type_other, TypeIcons.other),
    ;

    companion object {
        fun of(key: String?): DeviceType? = entries.firstOrNull { it.name == key }
    }
}

/** Иконки Material Icons (Apache 2.0), 24×24, заливка — через tint. */
object TypeIcons {
    private fun icon(name: String, path: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(addPathNodes(path), fill = SolidColor(Color.Black))
            .build()

    val router = icon(
        "router",
        "M20.2,5.9l0.8,-0.8C19.6,3.7 17.8,3 16,3s-3.6,0.7 -5,2.1l0.8,0.8C13,4.8 14.5,4.2 16,4.2s3,0.6 4.2,1.7z" +
            "M19.3,6.7c-0.9,-0.9 -2.1,-1.4 -3.3,-1.4s-2.4,0.5 -3.3,1.4l0.8,0.8c0.7,-0.7 1.6,-1 2.5,-1 0.9,0 1.8,0.3 2.5,1l0.8,-0.8z" +
            "M19,13h-2L17,9h-2v4L5,13c-1.1,0 -2,0.9 -2,2v4c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2v-4c0,-1.1 -0.9,-2 -2,-2z" +
            "M8,18L6,18v-2h2v2zM11.5,18h-2v-2h2v2zM15,18h-2v-2h2v2z",
    )
    val phone = icon(
        "phone",
        "M17,1.01L7,1c-1.1,0 -1.99,0.9 -1.99,2v18c0,1.1 0.89,2 1.99,2h10c1.1,0 2,-0.9 2,-2V3c0,-1.1 -0.9,-1.99 -2,-1.99z" +
            "M17,19H7V5h10v14z",
    )
    val laptop = icon(
        "laptop",
        "M20,18c1.1,0 1.99,-0.9 1.99,-2L22,6c0,-1.1 -0.9,-2 -2,-2H4c-1.1,0 -2,0.9 -2,2v10c0,1.1 0.9,2 2,2H0v2h24v-2h-4z" +
            "M4,6h16v10H4V6z",
    )
    val computer = icon(
        "computer",
        "M20,2H4c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h7v2H8v2h8v-2h-3v-2h7c1.1,0 2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2z" +
            "M20,16H4V4h16v12z",
    )
    val tablet = icon(
        "tablet",
        "M18,0H6C4.34,0 3,1.34 3,3v18c0,1.66 1.34,3 3,3h12c1.66,0 3,-1.34 3,-3V3c0,-1.66 -1.34,-3 -3,-3z" +
            "M14,22h-4v-1h4v1zM19.25,19H4.75V3h14.5v16z",
    )
    val tv = icon(
        "tv",
        "M21,6h-7.59l3.29,-3.29L16,2l-4,4 -4,-4 -0.71,0.71L10.59,6H3c-1.1,0 -2,0.89 -2,2v12c0,1.1 0.9,2 2,2h18" +
            "c1.1,0 2,-0.9 2,-2V8c0,-1.11 -0.9,-2 -2,-2zM21,20H3V8h18v12zM9,10v8l7,-4z",
    )
    val printer = icon(
        "printer",
        "M19,8H5c-1.66,0 -3,1.34 -3,3v6h4v4h12v-4h4v-6c0,-1.66 -1.34,-3 -3,-3zM16,19H8v-5h8v5z" +
            "M19,12c-0.55,0 -1,-0.45 -1,-1s0.45,-1 1,-1 1,0.45 1,1 -0.45,1 -1,1zM18,3H6v4h12V3z",
    )
    val camera = icon(
        "camera",
        "M17,10.5V7c0,-0.55 -0.45,-1 -1,-1H4c-0.55,0 -1,0.45 -1,1v10c0,0.55 0.45,1 1,1h12c0.55,0 1,-0.45 1,-1v-3.5l4,4v-11l-4,4z",
    )
    val smartHome = icon(
        "smart_home",
        "M9,21c0,0.55 0.45,1 1,1h4c0.55,0 1,-0.45 1,-1v-1H9v1z" +
            "M12,2C8.14,2 5,5.14 5,9c0,2.38 1.19,4.47 3,5.74V17c0,0.55 0.45,1 1,1h6c0.55,0 1,-0.45 1,-1v-2.26" +
            "c1.81,-1.27 3,-3.36 3,-5.74 0,-3.86 -3.14,-7 -7,-7z",
    )
    val console = icon(
        "console",
        "M21,6H3c-1.1,0 -2,0.9 -2,2v8c0,1.1 0.9,2 2,2h18c1.1,0 2,-0.9 2,-2V8c0,-1.1 -0.9,-2 -2,-2z" +
            "M11,13H8v3H6v-3H3v-2h3V8h2v3h3v2z" +
            "M15.5,15c-0.83,0 -1.5,-0.67 -1.5,-1.5s0.67,-1.5 1.5,-1.5 1.5,0.67 1.5,1.5 -0.67,1.5 -1.5,1.5z" +
            "M19.5,12c-0.83,0 -1.5,-0.67 -1.5,-1.5S18.67,9 19.5,9s1.5,0.67 1.5,1.5 -0.67,1.5 -1.5,1.5z",
    )
    val nas = icon(
        "nas",
        "M2,20h20v-4H2v4zM4,17h2v2H4v-2zM2,4v4h20V4H2zM6,7H4V5h2v2zM2,14h20v-4H2v4zM4,11h2v2H4v-2z",
    )
    val other = icon(
        "other",
        "M6,10c-1.1,0 -2,0.9 -2,2s0.9,2 2,2 2,-0.9 2,-2 -0.9,-2 -2,-2z" +
            "M18,10c-1.1,0 -2,0.9 -2,2s0.9,2 2,2 2,-0.9 2,-2 -0.9,-2 -2,-2z" +
            "M12,10c-1.1,0 -2,0.9 -2,2s0.9,2 2,2 2,-0.9 2,-2 -0.9,-2 -2,-2z",
    )

    /** Тип не задан. */
    val unknown = icon(
        "unknown",
        "M18,1H6c-1.1,0 -2,0.9 -2,2v18c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V3c0,-1.1 -0.9,-2 -2,-2zM18,19H6V5h12v14z" +
            "M12.01,6c-1.65,0 -3,1.35 -3,3h1.5c0,-0.82 0.68,-1.5 1.5,-1.5s1.5,0.68 1.5,1.5c0,1.5 -2.25,1.5 -2.25,3.75h1.5" +
            "c0,-1.5 2.25,-1.5 2.25,-3.75 0,-1.65 -1.35,-3 -3,-3zM11.25,16h1.5v1.5h-1.5z",
    )

    /** Сама плата NodeMCU. */
    val board = icon(
        "board",
        "M15,9H9v6h6V9zM13,13h-2v-2h2v2z" +
            "M21,11V9h-2V7c0,-1.1 -0.9,-2 -2,-2h-2V3h-2v2h-2V3H9v2H7c-1.1,0 -2,0.9 -2,2v2H3v2h2v2H3v2h2v2c0,1.1 0.9,2 2,2h2v2h2v-2" +
            "h2v2h2v-2h2c1.1,0 2,-0.9 2,-2v-2h2v-2h-2v-2h2zM17,17H7V7h10v10z",
    )
}

/** Иконка в списке: тип пользователя, иначе уверенный автотип. */
fun ru.dmitriyt.nodemcunetscanner.data.DeviceItem.listIcon(): ImageVector =
    (DeviceType.of(device.userType) ?: DeviceType.of(confidentAutoType))?.icon ?: TypeIcons.unknown
