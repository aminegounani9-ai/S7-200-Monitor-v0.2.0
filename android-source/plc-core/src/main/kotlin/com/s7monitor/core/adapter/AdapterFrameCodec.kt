package com.s7monitor.core.adapter

import com.s7monitor.core.bytes
import com.s7monitor.core.u8

/**
 * Framing between the host and the Siemens PC Adapter USB (6ES7 972-0CB20-0XA0).
 *
 *     data frame:   7E  control  length  (255 - length)  payload...  crcLo crcHi  7E
 *     short frame:  7E  control  crcLo crcHi  7E
 *
 * The CRC is CRC-16/X.25 over everything between the flags. The length field delimits the
 * payload, so a 7E inside it is not escaped.
 *
 * Siemens does not publish this format. It is implemented from the behaviour of the open source
 * libraries libnodave ("MPI3" transport) and mpi-s7; see docs/PROTOCOL.md for sources and validation status.
 */
object AdapterFrameCodec {
    const val FLAG = 0x7E
    const val MAX_PAYLOAD = 0xFF

    fun crc16(data: ByteArray, from: Int = 0, to: Int = data.size): Int {
        var crc = 0xFFFF
        for (i in from until to) {
            crc = crc xor data[i].u8()
            repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0x8408 else crc ushr 1 }
        }
        return crc xor 0xFFFF
    }

    fun encodeShort(control: Int): ByteArray {
        val crc = crc16(bytes(control))
        return bytes(FLAG, control, crc and 0xFF, crc ushr 8, FLAG)
    }

    fun encodeData(control: Int, payload: ByteArray): ByteArray {
        require(payload.size in 1..MAX_PAYLOAD) { "Adapter payload must be 1..$MAX_PAYLOAD bytes" }
        val body = bytes(control, payload.size, 0xFF - payload.size) + payload
        val crc = crc16(body)
        return bytes(FLAG) + body + bytes(crc and 0xFF, crc ushr 8, FLAG)
    }
}

sealed interface AdapterFrame {
    val control: Int

    data class Short(override val control: Int) : AdapterFrame
    class Data(override val control: Int, val payload: ByteArray) : AdapterFrame
}

/** Reassembles frames from USB transfers of any size, and resynchronises after damaged bytes. */
class AdapterFrameAssembler {
    private var buffer = ByteArray(0)

    /** Bytes thrown away because they were not part of a valid frame. */
    var discardedBytes = 0L
        private set

    fun append(data: ByteArray) {
        buffer += data
    }

    fun clear() {
        buffer = ByteArray(0)
    }

    /** The next complete valid frame, or null when more bytes are needed. */
    fun next(): AdapterFrame? {
        while (buffer.isNotEmpty()) {
            if (buffer[0].u8() != AdapterFrameCodec.FLAG) {
                drop(1, true)
                continue
            }
            if (buffer.size < 5) return null
            if (buffer[4].u8() == AdapterFrameCodec.FLAG && crcMatches(bodyEnd = 2)) {
                return AdapterFrame.Short(buffer[1].u8()).also { drop(5, false) }
            }
            val length = buffer[2].u8()
            if (length == 0 || length + buffer[3].u8() != 0xFF) {
                drop(1, true)
                continue
            }
            val total = length + 7
            if (buffer.size < total) return null
            if (buffer[total - 1].u8() == AdapterFrameCodec.FLAG && crcMatches(bodyEnd = 4 + length)) {
                val frame = AdapterFrame.Data(buffer[1].u8(), buffer.copyOfRange(4, 4 + length))
                drop(total, false)
                return frame
            }
            drop(1, true)
        }
        return null
    }

    private fun crcMatches(bodyEnd: Int): Boolean =
        AdapterFrameCodec.crc16(buffer, 1, bodyEnd) == (buffer[bodyEnd].u8() or (buffer[bodyEnd + 1].u8() shl 8))

    private fun drop(count: Int, damaged: Boolean) {
        buffer = buffer.copyOfRange(count, buffer.size)
        if (damaged) discardedBytes += count
    }
}
