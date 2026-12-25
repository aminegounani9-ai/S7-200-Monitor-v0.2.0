package com.s7monitor.core.plc

/**
 * S7-200 memory areas readable with the S7 "read variable" service.
 *
 * [size] is the documented extent for a CPU 226 in bytes, or in elements for T and C.
 * Early CPU 226 releases have 5120 bytes of V memory instead of 10240; the PLC itself refuses
 * addresses it does not have.
 */
enum class MemoryArea(
    val symbol: String,
    val code: Int,
    val unit: Unit,
    val size: Int,
    val block: Int = 0
) {
    INPUTS("I", 0x81, Unit.BYTE, 16),
    OUTPUTS("Q", 0x82, Unit.BYTE, 16),
    MARKERS("M", 0x83, Unit.BYTE, 32),
    VARIABLES("V", 0x84, Unit.BYTE, 10240, block = 1),
    SPECIAL("SM", 0x05, Unit.BYTE, 550),
    SEQUENCE("S", 0x04, Unit.BYTE, 32),
    ANALOG_IN("AI", 0x06, Unit.WORD, 64),
    ANALOG_OUT("AQ", 0x07, Unit.WORD, 64),
    TIMERS("T", 0x1F, Unit.ELEMENT, 256),
    COUNTERS("C", 0x1E, Unit.ELEMENT, 256);

    enum class Unit { BYTE, WORD, ELEMENT }
}
