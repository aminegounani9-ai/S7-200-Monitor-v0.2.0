package com.s7monitor.core.ppi

import com.s7monitor.core.bytes
import com.s7monitor.core.u8

/**
 * PPI telegrams as they appear on the RS-485 wire.
 *
 * The PC Adapter USB does not accept these bytes: it builds bus telegrams itself. The codec is
 * kept to decode bus captures, and for a future serial PC/PPI cable.
 */
object PpiFrameCodec {
    const val SD1 = 0x10
    const val SD2 = 0x68
    const val ACK = 0xE5
    const val END = 0x16

    class Frame(val destination: Int, val source: Int, val control: Int, val payload: ByteArray)

    fun encodeSd1(destination: Int, source: Int, control: Int): ByteArray {
        val body = bytes(destination, source, control)
        return bytes(SD1) + body + bytes(checksum(body), END)
    }

    fun encodeSd2(destination: Int, source: Int, control: Int, payload: ByteArray): ByteArray {
        require(payload.size in 0..246) { "PPI payload too long" }
        val body = bytes(destination, source, control) + payload
        return bytes(SD2, body.size, body.size, SD2) + body + bytes(checksum(body), END)
    }

    /** Decodes one complete SD2 telegram, or returns null when length or checksum is wrong. */
    fun decodeSd2(data: ByteArray): Frame? {
        if (data.size < 9 || data[0].u8() != SD2 || data[3].u8() != SD2) return null
        val length = data[1].u8()
        if (data[2].u8() != length || data.size != length + 6 || data.last().u8() != END) return null
        val body = data.copyOfRange(4, 4 + length)
        if (checksum(body) != data[data.size - 2].u8()) return null
        return Frame(body[0].u8(), body[1].u8(), body[2].u8(), body.copyOfRange(3, body.size))
    }

    private fun checksum(body: ByteArray) = body.sumOf { it.u8() } and 0xFF
}
