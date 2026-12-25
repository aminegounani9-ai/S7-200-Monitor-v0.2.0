package com.s7monitor.core.s7

import com.s7monitor.core.bytes

/**
 * Blocks the application may copy out of the CPU, with their S7-200 names. The system block is
 * left out on purpose: it holds the password settings.
 */
enum class PlcBlock(val label: String, private val blockName: String) {
    PROGRAM("OB1", "_0800001A"),
    DATA("DB1", "_0A00001A");

    internal fun startRequest(): ByteArray = bytes(0x1D, 0, 0, 0, 0, 0, 0, 0, blockName.length) + blockName.toByteArray(Charsets.US_ASCII)
}
