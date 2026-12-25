package com.s7monitor.core.plc

enum class DataType(val label: String, val bytes: Int) {
    BIT("BOOL", 1), BYTE("BYTE", 1), WORD("WORD", 2), DWORD("DWORD", 4), ELEMENT("RAW", 0)
}

/** An S7-200 address in Siemens notation: I0.0, QB1, VW100, SMB34, AIW4, T37, C5. */
data class PlcAddress(val area: MemoryArea, val type: DataType, val offset: Int, val bit: Int = 0) {
    override fun toString(): String = when (type) {
        DataType.BIT -> "${area.symbol}$offset.$bit"
        DataType.BYTE -> "${area.symbol}B$offset"
        DataType.WORD -> "${area.symbol}W$offset"
        DataType.DWORD -> "${area.symbol}D$offset"
        DataType.ELEMENT -> "${area.symbol}$offset"
    }

    companion object {
        private val BIT_PATTERN = Regex("(SM|[IQMVS])(\\d{1,5})\\.([0-7])")
        private val SIZED_PATTERN = Regex("(SM|AI|AQ|[IQMVS])([BWD])(\\d{1,5})")
        private val ELEMENT_PATTERN = Regex("([TC])(\\d{1,3})")

        /** Parses [text], accepting the German/French E and A for inputs and outputs. */
        fun parse(text: String): PlcAddress? {
            val clean = text.trim().uppercase().removePrefix("%")
                .replace(Regex("^E(?=[BWD]?\\d)"), "I").replace(Regex("^A(?=[BWD]?\\d)"), "Q")
            BIT_PATTERN.matchEntire(clean)?.let { match ->
                val (area, offset, bit) = match.destructured
                return build(area, DataType.BIT, offset.toInt(), bit.toInt())
            }
            SIZED_PATTERN.matchEntire(clean)?.let { match ->
                val (area, size, offset) = match.destructured
                val type = when (size) { "B" -> DataType.BYTE; "W" -> DataType.WORD; else -> DataType.DWORD }
                return build(area, type, offset.toInt())
            }
            ELEMENT_PATTERN.matchEntire(clean)?.let { match ->
                val (area, offset) = match.destructured
                return build(area, DataType.ELEMENT, offset.toInt())
            }
            return null
        }

        private fun build(symbol: String, type: DataType, offset: Int, bit: Int = 0): PlcAddress? {
            val area = MemoryArea.entries.first { it.symbol == symbol }
            val fits = when (area.unit) {
                MemoryArea.Unit.BYTE -> offset + type.bytes <= area.size
                // Analog values are words at even addresses.
                MemoryArea.Unit.WORD -> type == DataType.WORD && offset % 2 == 0 && offset < area.size
                MemoryArea.Unit.ELEMENT -> offset < area.size
            }
            return if (fits) PlcAddress(area, type, offset, bit) else null
        }
    }
}

/** A value read from the PLC, in the representations the memory explorer shows. */
class PlcValue(val address: PlcAddress, val raw: ByteArray, val timestamp: Long) {
    private val unsigned: Long? =
        if (address.type == DataType.ELEMENT) null
        else raw.fold(0L) { total, byte -> (total shl 8) or (byte.toLong() and 0xFF) }

    val bit: Boolean?
        get() = if (address.type == DataType.BIT) (raw[0].toInt() shr address.bit) and 1 == 1 else null

    val hex: String get() = raw.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }

    val binary: String
        get() = raw.joinToString(" ") { (it.toInt() and 0xFF).toString(2).padStart(8, '0') }

    /** Decimal value. Timer and counter elements stay raw: their layout is not validated. */
    val decimal: String
        get() = when {
            unsigned == null -> "-"
            address.type == DataType.BIT -> if (bit == true) "1" else "0"
            else -> {
                val bits = raw.size * 8
                val signed = if (unsigned >= 1L shl (bits - 1)) unsigned - (1L shl bits) else unsigned
                if (signed == unsigned) "$unsigned" else "$unsigned ($signed)"
            }
        }
}
