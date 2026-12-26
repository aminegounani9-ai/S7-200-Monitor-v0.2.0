package com.s7monitor.core

import com.s7monitor.core.adapter.AdapterFrame
import com.s7monitor.core.adapter.AdapterFrameAssembler
import com.s7monitor.core.adapter.AdapterFrameCodec
import com.s7monitor.core.adapter.UsbBulkPort

/**
 * Test double for the adapter with a PLC behind it. TEST FIXTURE ONLY: it must never be
 * reachable from the application. It encodes our reading of mpi-s7 and libnodave, so passing tests show
 * consistency with that description, not that a real adapter or CPU behaves this way.
 */
class SimulatedAdapter(private val packetSize: Int = 64) : UsbBulkPort {
    val memory = mutableMapOf<Int, ByteArray>()
    val received = mutableListOf<ByteArray>()
    /** Answer to the next wake-up. Ending the session makes it CE again. */
    var wakeAnswer = 0xCE
    /** Answers to the next bus configurations. Without any, the adapter gives its version, meaning success. */
    val configurationAnswers = ArrayDeque<String>()
    /** Keeps the configuration answer until the host returns the keep-alive. */
    var demandsKeepAlive = false
    private var held: ByteArray? = null
    /** Frames the host numbered or confirmed wrongly. */
    var violations = 0
        private set
    private var expected = 0
    private var sent = 0
    private var confirmed = 0
    var plcPresent = true
    @Volatile var silent = false
    var corruptNext = false
    var modeByte: Int? = 0x08
    var pduLength = 240
    /** Bus speed code the PLC listens to, or null for any. */
    var plcSpeed: Int? = null
    private var speed = 0
    /** Compiled program block, or null when the CPU refuses upload. */
    var program: ByteArray? = null
    var uploadOpen = false
    private var uploaded = 0
    private val incoming = AdapterFrameAssembler()
    private val outgoing = ArrayDeque<ByteArray>()

    override fun write(data: ByteArray, timeoutMs: Int) {
        received += data
        incoming.append(data)
        while (true) handle(incoming.next() ?: break)
    }

    override fun read(timeoutMs: Int): ByteArray =
        outgoing.removeFirstOrNull() ?: ByteArray(0).also { Thread.sleep(minOf(timeoutMs, 5).toLong()) }

    override fun close() = Unit

    private fun handle(frame: AdapterFrame) {
        if (silent) return
        if (frame is AdapterFrame.Short) {
            when (frame.control) {
                0xFC -> {
                    expected = 0
                    sent = 0
                    confirmed = 0
                    queue(AdapterFrameCodec.encodeShort(wakeAnswer))
                }
                0xCA -> { wakeAnswer = 0xCE; queue(AdapterFrameCodec.encodeShort(0xCE)) }
                in 0x88..0x8F -> held?.let { held = null; answer(it) } ?: run { confirmed = frame.control and 7 }
            }
            return
        }
        // Both sides count their own frames and tell the number they expect next.
        if (frame.control ushr 4 != expected || frame.control and 7 != sent || confirmed != sent) {
            violations++
            return
        }
        expected = (expected + 1) and 7
        queue(AdapterFrameCodec.encodeShort(0x88 or expected))
        val p = (frame as AdapterFrame.Data).payload
        val header = bytes(0x04, 0x80, 0x00, 0x0C, 0x14, 0x07)
        when {
            p[0].u8() == 0x01 && p[1].u8() == 0x03 -> {
                // The S7-300 form is confirmed but never answered, as the real adapter did on 2026-12-26.
                if (p.size != 35) return
                speed = p[15].u8()
                val reply = bytes(0x01, 0x03, 0x20) + (configurationAnswers.removeFirstOrNull() ?: VERSION).toByteArray()
                if (demandsKeepAlive) {
                    held = reply
                    queue(AdapterFrameCodec.encodeShort(0x88 or expected))
                } else answer(reply)
            }
            p[0].u8() == 0x01 && p[1].u8() == 0x0D -> answer(bytes(0x01, 0x0D, 0x20) + VERSION.toByteArray())
            p[0].u8() == 0x01 -> answer(bytes(0x01, p[1].u8(), 0x20))
            p.size > 6 && p[6].u8() == 0xE0 ->
                answer(header + if (plcPresent && (plcSpeed ?: speed) == speed) bytes(0xD0, 0x04, 0x00) else bytes(0x80))
            p.size > 6 && p[6].u8() == 0x05 -> answer(header + bytes(0x05, 0x01))
            p.size > 6 && p[6].u8() == 0x80 -> answer(header + bytes(0xC0))
            p.size > 8 && p[6].u8() == 0xF1 -> {
                answer(header + bytes(0xB0, 0x01, p[7].u8()))
                answer(header + bytes(0xF1, 0x01) + plc(p.copyOfRange(8, p.size)))
            }
        }
    }

    private fun answer(payload: ByteArray) {
        queue(AdapterFrameCodec.encodeData((sent shl 4) or expected, payload))
        sent = (sent + 1) and 7
    }

    private fun queue(frame: ByteArray) {
        if (corruptNext && frame.size > 20) {
            corruptNext = false
            frame[12] = (frame[12].toInt() xor 1).toByte()
        }
        frame.toList().chunked(packetSize).forEach { outgoing.addLast(it.toByteArray()) }
    }

    private fun plc(request: ByteArray): ByteArray {
        val reference = request.copyOfRange(4, 6)
        fun reply(type: Int, parameters: ByteArray, data: ByteArray, error: Int = 0) =
            bytes(0x32, type, 0, 0) + reference + u16Bytes(parameters.size) + u16Bytes(data.size) +
                (if (type == 7) ByteArray(0) else u16Bytes(error)) + parameters + data
        if (request[1].u8() == 0x07 && request[15].u8() == 0x43) {
            val list = if (request[16].u8() == 1) "08".toByteArray() + bytes(0, 1) + "0B".toByteArray() + bytes(0, 1) else bytes(0, 1, 0x22, 0)
            return reply(7, bytes(0, 1, 0x12, 8, 0x12, 0x83, request[16].u8(), 0, 0, 0, 0, 0), bytes(0xFF, 9, 0, list.size) + list)
        }
        if (request[1].u8() == 0x07) {
            val mode = modeByte ?: return reply(7, bytes(0, 1, 0x12, 8, 0x12, 0x84, 1, 0, 0, 0, 0x81, 0x04), bytes(0x0A, 0, 0, 0))
            val list = bytes(0x04, 0x24, 0, 0, 0, 20, 0, 1) + bytes(0x43, 0x02, 0xFF, mode) + ByteArray(16)
            return reply(7, bytes(0, 1, 0x12, 8, 0x12, 0x84, 1, 0, 0, 0, 0, 0), bytes(0xFF, 9, 0, list.size) + list)
        }
        if (request[10].u8() == 0xF0) return reply(3, bytes(0xF0, 0, 0, 1, 0, 1) + u16Bytes(pduLength), ByteArray(0))
        when (request[10].u8()) {
            0x1D -> {
                if (program == null) return reply(3, ByteArray(0), ByteArray(0), 0xD241)
                uploadOpen = true
                uploaded = 0
                return reply(3, bytes(0x1D, 0, 1, 0, 0, 0, 0, 7), ByteArray(0))
            }
            0x1E -> {
                val part = program!!.copyOfRange(uploaded, minOf(uploaded + 100, program!!.size))
                uploaded += part.size
                return reply(3, bytes(0x1E, if (uploaded < program!!.size) 1 else 0), u16Bytes(part.size) + bytes(0, 0xFB) + part)
            }
            0x1F -> {
                uploadOpen = false
                return reply(3, bytes(0x1F), ByteArray(0))
            }
        }
        val item = request.copyOfRange(12, 24)
        val area = item[8].u8()
        val source = memory[area] ?: return reply(3, bytes(4, 1), bytes(0x03, 0, 0, 0))
        val count = item.u16(4)
        val address = (item[9].u8() shl 16) or item.u16(10)
        val (start, size) = when (item[3].u8()) {
            0x02 -> address / 8 to count
            0x04 -> address / 8 to count * 2
            else -> address * 2 to 2
        }
        if (start + size > source.size) return reply(3, bytes(4, 1), bytes(0x05, 0, 0, 0))
        val octets = item[3].u8() > 4
        return reply(
            3, bytes(4, 1),
            bytes(0xFF, if (octets) 9 else 4) + u16Bytes(if (octets) size else size * 8) + source.copyOfRange(start, start + size)
        )
    }

    private companion object {
        const val VERSION = "SIMULATED"
    }
}
