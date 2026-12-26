package com.s7monitor.core.s7

import com.s7monitor.core.LinkException
import com.s7monitor.core.LinkLayer
import com.s7monitor.core.LinkMonitor
import com.s7monitor.core.S7ErrorException
import com.s7monitor.core.bytes
import com.s7monitor.core.plc.DataType
import com.s7monitor.core.plc.MemoryArea
import com.s7monitor.core.plc.PlcAddress
import com.s7monitor.core.plc.PlcValue
import com.s7monitor.core.toHex
import com.s7monitor.core.u16
import com.s7monitor.core.u16Bytes
import com.s7monitor.core.u8
import java.io.ByteArrayOutputStream

enum class CpuMode { RUN, STOP, UNKNOWN }

/** Read-only S7 requests. Each answer is checked against the request before a value is returned. */
class S7Client(
    private val link: PduLink,
    private val monitor: LinkMonitor,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private var reference = 0

    var pduLength = 0
        private set

    /** Negotiates the message size. This is the first proof that a CPU speaks S7 to us. */
    fun setup() {
        val answer = request(bytes(0xF0, 0x00, 0x00, 0x01, 0x00, 0x01) + u16Bytes(REQUESTED_PDU))
        val parameters = answer.parameters
        if (parameters.size < 8 || parameters[0].u8() != 0xF0) {
            throw malformed("setup", parameters)
        }
        pduLength = parameters.u16(6)
        if (pduLength < 32) throw malformed("PDU length", parameters)
    }

    /** Reads bytes (or words for AI/AQ), splitting the range to fit the negotiated message size. */
    fun readRange(area: MemoryArea, start: Int, length: Int): ByteArray {
        require(area.unit != MemoryArea.Unit.ELEMENT) { "Timers and counters are read one at a time" }
        require(start >= 0 && length > 0 && start + length <= area.size) { "Range outside ${area.symbol}" }
        check(pduLength > 0) { "S7 session is not set up" }
        val result = ByteArray(length)
        var done = 0
        while (done < length) {
            // 12 header, 2 parameter and 4 data-header bytes surround the values in an answer.
            val count = minOf(length - done, (pduLength - 18).coerceAtMost(MAX_READ) and 1.inv())
            readItem(area, start + done, count).copyInto(result, done)
            done += count
        }
        return result
    }

    /** Reads an area from 0 up to the first address the PLC refuses: smaller CPUs end earlier. */
    fun readAvailable(area: MemoryArea): ByteArray {
        var data = ByteArray(0)
        try {
            while (data.size < area.size) data += readRange(area, data.size, minOf(BLOCK, area.size - data.size))
        } catch (error: S7ErrorException) {
            // Nothing read at all is a real failure.
            if (data.isEmpty()) throw error
        }
        return data
    }

    fun read(address: PlcAddress): PlcValue {
        val raw =
            if (address.type == DataType.ELEMENT) readItem(address.area, address.offset, null)
            else readRange(address.area, address.offset, address.type.bytes)
        return PlcValue(address, raw, clock())
    }

    /**
     * Copies a compiled block out of the CPU. The PLC keeps its program and its mode. The requests
     * are those of libnodave. On the first CPU 226 tested, the CPU answered that OB1 does not exist.
     */
    fun readBlock(block: PlcBlock): ByteArray {
        val opened = request(block.startRequest()).parameters
        if (opened.size < 8 || opened[0].u8() != 0x1D) throw malformed("upload start", opened)
        val session = opened[7].u8()
        val result = ByteArrayOutputStream()
        try {
            do {
                val answer = request(bytes(0x1E, 0, 0, 0, 0, 0, 0, session))
                if (answer.parameters.size < 2 || answer.parameters[0].u8() != 0x1E) throw malformed("upload", answer.parameters)
                val data = answer.data
                // Length, two header bytes, then the content.
                if (data.size < 5 || data.u16(0) != data.size - 4) throw malformed("upload length", data)
                result.write(data, 4, data.size - 4)
                if (result.size() > MAX_BLOCK) throw LinkException(LinkLayer.S7, "The block is larger than any S7-200 block")
            } while (answer.parameters[1].u8() != 0)
        } catch (error: Exception) {
            // The CPU must not keep the session open. The first failure is the one to report.
            try { request(bytes(0x1F, 0, 0, 0, 0, 0, 0, session)) } catch (ignored: LinkException) { error.addSuppressed(ignored) }
            throw error
        }
        request(bytes(0x1F, 0, 0, 0, 0, 0, 0, session))
        return result.toByteArray()
    }

    /** Blocks the CPU says it holds, for example "08: 1 (1)" for OB1. Requests as in libnodave. */
    fun listBlocks(): String {
        val types = userData(PlcBlock.LIST_TYPES, PlcBlock.NO_DATA)
        return types.toList().chunked(4).filter { it.size == 4 }.joinToString(", ") { entry ->
            val raw = entry.toByteArray()
            val type = String(raw, 0, 2, Charsets.ISO_8859_1)
            val block = PlcBlock.entries.firstOrNull { it.type == type }
            val numbers = if (block == null || raw.u16(2) == 0) "" else try {
                userData(PlcBlock.LIST_OF_TYPE, block.listData()).toList().chunked(4).filter { it.size == 4 }
                    .joinToString(" ", " (", ")") { it.toByteArray().u16(0).toString() }
            } catch (error: S7ErrorException) {
                " (${error.message})"
            }
            "$type: ${raw.u16(2)}$numbers"
        }
    }

    /** One system information request. Returns the content after the 4 data-header bytes. */
    private fun userData(parameters: ByteArray, data: ByteArray): ByteArray {
        val answer = request(parameters, data, USER_DATA)
        if (answer.parameters.size >= 12 && answer.parameters.u16(10) != 0) throw refusal(answer.parameters.u16(10))
        if (answer.data.size < 4) throw malformed("system information", answer.data)
        if (answer.data[0].u8() != 0xFF) throw refusal(answer.data[0].u8())
        return answer.data.copyOfRange(4, answer.data.size)
    }

    /** Text of the CPU identification area, for example the CPU type and firmware release. */
    fun readIdentification(): String {
        val raw = readItem(code = 0x03, block = 0, transport = 0x02, count = 20, address = 0, expected = 20)
        val text = String(raw, Charsets.ISO_8859_1)
        return if (text.all { it in ' '..'~' }) text.trim() else raw.toHex()
    }

    /**
     * Operating mode from system status list 0x0424. This service is documented for S7-300/400.
     * An S7-200 may refuse it, so anything but an exact match is reported as UNKNOWN.
     */
    fun readCpuMode(): CpuMode {
        val answer = request(
            bytes(0x00, 0x01, 0x12, 0x04, 0x11, 0x44, 0x01, 0x00),
            bytes(0xFF, 0x09, 0x00, 0x04, 0x04, 0x24, 0x00, 0x00),
            USER_DATA
        )
        val parameters = answer.parameters
        if (parameters.size >= 12 && parameters.u16(10) != 0) throw refusal(parameters.u16(10))
        val data = answer.data
        // 4 data-header bytes, 8 list-header bytes, then the record: event(2), flags(1), mode(1).
        if (data.size < 16 || data[0].u8() != 0xFF || data.u16(4) != 0x0424) return CpuMode.UNKNOWN
        return when (data[15].u8() and 0x0F) {
            0x08 -> CpuMode.RUN
            0x03 -> CpuMode.STOP
            else -> CpuMode.UNKNOWN
        }
    }

    /** [length] is in bytes; null reads a single timer or counter element. */
    private fun readItem(area: MemoryArea, start: Int, length: Int?): ByteArray = when (area.unit) {
        MemoryArea.Unit.BYTE -> readItem(area.code, area.block, 0x02, length!!, start * 8, length)
        MemoryArea.Unit.WORD -> readItem(area.code, 0, 0x04, length!! / 2, start * 8, length)
        MemoryArea.Unit.ELEMENT -> readItem(area.code, 0, area.code, 1, start, null)
    }

    private fun readItem(
        code: Int, block: Int, transport: Int, count: Int, address: Int, expected: Int?
    ): ByteArray {
        val item = bytes(0x12, 0x0A, 0x10, transport) + u16Bytes(count) + u16Bytes(block) +
            bytes(code, address shr 16, address shr 8, address)
        val answer = request(bytes(0x04, 0x01) + item)
        val parameters = answer.parameters
        if (parameters.size < 2 || parameters[0].u8() != 0x04 || parameters[1].u8() != 1) {
            throw malformed("read", parameters)
        }
        val data = answer.data
        if (data.isEmpty()) throw malformed("read data", data)
        if (data[0].u8() != 0xFF) throw refusal(data[0].u8())
        if (data.size < 5) throw malformed("read data", data)
        val size = when (data[1].u8()) {
            0x04 -> data.u16(2) / 8
            0x09, 0x03 -> data.u16(2)
            else -> throw malformed("read data type", data)
        }
        if (size == 0 || data.size < 4 + size || (expected != null && size != expected)) {
            throw malformed("read length", data)
        }
        return data.copyOfRange(4, 4 + size)
    }

    private class Answer(val parameters: ByteArray, val data: ByteArray)

    private fun request(parameters: ByteArray, data: ByteArray = ByteArray(0), type: Int = JOB): Answer {
        reference = if (reference == 0xFFFF) 1 else reference + 1
        val header = bytes(0x32, type, 0x00, 0x00) + u16Bytes(reference) +
            u16Bytes(parameters.size) + u16Bytes(data.size)
        return monitor.measure { parse(link.exchange(header + parameters + data), type) }
    }

    private fun parse(pdu: ByteArray, requestType: Int): Answer {
        if (pdu.size < 10 || pdu[0].u8() != 0x32) throw malformed("header", pdu)
        val type = pdu[1].u8()
        val headerLength = if (type == 0x02 || type == 0x03) 12 else 10
        if (pdu.size < headerLength) throw malformed("header", pdu)
        if (pdu.u16(4) != reference) {
            throw LinkException(LinkLayer.S7, "Answer belongs to another request (${pdu.u16(4)}, expected $reference)")
        }
        if (headerLength == 12 && pdu.u16(10) != 0) throw refusal(pdu.u16(10))
        if (type != (if (requestType == JOB) 0x03 else USER_DATA)) throw malformed("message type", pdu)
        val parametersEnd = headerLength + pdu.u16(6)
        val dataEnd = parametersEnd + pdu.u16(8)
        if (pdu.size < dataEnd) throw malformed("length", pdu)
        return Answer(pdu.copyOfRange(headerLength, parametersEnd), pdu.copyOfRange(parametersEnd, dataEnd))
    }

    private fun malformed(what: String, data: ByteArray) =
        LinkException(LinkLayer.S7, "Unexpected $what in PLC answer: ${data.toHex()}")

    private fun refusal(code: Int): S7ErrorException {
        val reason = when (code) {
            0x01 -> "no module at this address"
            0x03, 0x0A -> "item not available in this PLC"
            0x05 -> "address out of range"
            0x06 -> "data type not supported"
            0x8104 -> "function not supported by this CPU"
            0xD209 -> "the CPU does not have this block"
            0x8500 -> "wrong message size"
            0xD0A1, 0xD241 -> "blocked by the PLC protection level"
            else -> "refused by the PLC"
        }
        return S7ErrorException(code, "$reason (0x%02X)".format(code))
    }

    private companion object {
        const val JOB = 0x01
        const val USER_DATA = 0x07
        // An adapter frame carries 255 bytes at most, 8 of which address the connection.
        const val REQUESTED_PDU = 240
        const val MAX_READ = 200
        const val BLOCK = 128
        const val MAX_BLOCK = 256 * 1024
    }
}
