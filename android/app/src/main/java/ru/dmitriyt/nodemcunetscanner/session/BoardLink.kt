package ru.dmitriyt.nodemcunetscanner.session

import kotlinx.coroutines.flow.Flow

/**
 * Открытый канал до платы. [frames] — горячий поток строк (или маркеров переполнения);
 * он завершается при закрытии канала и завершается с ошибкой при сбое USB.
 */
interface BoardLink {
    val frames: Flow<LinkFrame>

    suspend fun send(line: String)

    fun close()
}

sealed interface LinkFrame {
    data class Line(val text: String) : LinkFrame
    data object Overflow : LinkFrame
}
