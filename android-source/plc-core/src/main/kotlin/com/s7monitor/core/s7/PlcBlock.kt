package com.s7monitor.core.s7

import com.s7monitor.core.bytes

/**
 * Blocks the application may copy out of the CPU, with their S7-200 names. The system block is
 * left out on purpose: it holds the password settings.
 */
enum class PlcBlock(val label: String, internal val type: String, private val blockName: String) {
    PROGRAM("OB1", "08", "_0800001A"),
    DATA("DB1", "0A", "_0A00001A");

    /** Data of the request that lists the blocks of this type. */
    internal fun listData(): ByteArray = bytes(0xFF, 0x09, 0x00, 0x02) + type.toByteArray(Charsets.US_ASCII)

    internal fun startRequest(): ByteArray = bytes(0x1D, 0, 0, 0, 0, 0, 0, 0, blockName.length) + blockName.toByteArray(Charsets.US_ASCII)

    internal companion object {
        /** How many blocks of each type exist, and which ones of one type. Both only list. */
        val LIST_TYPES = bytes(0x00, 0x01, 0x12, 0x04, 0x11, 0x43, 0x01, 0x00)
        val NO_DATA = bytes(0x0A, 0x00, 0x00, 0x00)
        val LIST_OF_TYPE = bytes(0x00, 0x01, 0x12, 0x04, 0x11, 0x43, 0x02, 0x00)
    }
}
