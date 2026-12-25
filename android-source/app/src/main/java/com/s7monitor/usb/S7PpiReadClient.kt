package com.s7monitor.usb

/**
 * Read-only S7-200 S7-PDU layer carried inside PPI frames.
 * The request builders in this class only implement Setup Communication and READ AREA.
 * There are deliberately no write, force, stop, start, or program-transfer operations.
 */
class S7PpiReadClient(
    private val transport: SiemensPpiTransport,
    private val station: Int = 2,
    private val localStation: Int = 0
) {
    private var sequence = 0
    var negotiatedPduLength: Int = 240
        private set
    var connected: Boolean = false
        private set

    @Synchronized
    fun connect() {
        val request = s7Header(0x01, nextSequence(), 8, 0) +
            byteArrayOf(0xF0.toByte(), 0x00) + u16(1) + u16(1) + u16(240)
        val response = transport.exchangePpi(request, station, localStation, 700)
        require(response.size >= 20 && u8(response[0]) == 0x32 && u8(response[1]) == 0x03) {
            "PLC did not return a valid S7 Setup Communication response"
        }
        val errorClass = u8(response[10])
        val errorCode = u8(response[11])
        require(errorClass == 0 && errorCode == 0) {
            "S7 setup rejected (error class 0x${errorClass.toString(16)}, code 0x${errorCode.toString(16)})"
        }
        require(u8(response[12]) == 0xF0 && u8(response[13]) == 0x00) {
            "Unexpected S7 setup response parameters"
        }
        negotiatedPduLength = ((u8(response[18]) shl 8) or u8(response[19])).coerceIn(64, 240)
        connected = true
    }

    @Synchronized
    fun readInputOutput(area: Int, startByte: Int = 0, byteCount: Int = 16): ByteArray {
        check(connected) { "PPI session is not connected" }
        require(area == 0x81 || area == 0x82) { "Only input (I) and output (Q) areas are allowed" }
        require(startByte >= 0 && byteCount in 1..16)
        val bitAddress = startByte * 8
        val address = byteArrayOf(
            ((bitAddress shr 16) and 0xFF).toByte(),
            ((bitAddress shr 8) and 0xFF).toByte(),
            (bitAddress and 0xFF).toByte()
        )
        val parameters = byteArrayOf(
            0x04, 0x01, 0x12, 0x0A, 0x10, 0x02
        ) + u16(byteCount) + u16(0) + byteArrayOf(area.toByte()) + address
        val request = s7Header(0x01, nextSequence(), parameters.size, 0) + parameters
        val response = transport.exchangePpi(request, station, localStation, 700)
        require(response.size >= 18 && u8(response[0]) == 0x32 && u8(response[1]) == 0x03) {
            "Invalid S7 read response"
        }
        val errorClass = u8(response[10])
        val errorCode = u8(response[11])
        require(errorClass == 0 && errorCode == 0) {
            "S7 read rejected (error class 0x${errorClass.toString(16)}, code 0x${errorCode.toString(16)})"
        }
        require(response[12] == 0x04.toByte() && response[13] == 0x01.toByte()) {
            "PLC returned an unexpected READ AREA response"
        }
        val dataStart = 12 + u16At(response, 6)
        require(dataStart + 4 <= response.size) { "Truncated S7 read data" }
        val returnCode = u8(response[dataStart])
        require(returnCode == 0xFF) {
            "PLC read failed (S7 return code 0x${returnCode.toString(16)})"
        }
        val transportSize = u8(response[dataStart + 1])
        require(transportSize == 0x04) { "Unexpected S7 data transport size 0x${transportSize.toString(16)}" }
        val bitLength = u16At(response, dataStart + 2)
        require(bitLength == byteCount * 8) {
            "PLC returned $bitLength bits; expected ${byteCount * 8}"
        }
        val dataStartOffset = dataStart + 4
        require(dataStartOffset + byteCount <= response.size) { "PLC data payload is truncated" }
        return response.copyOfRange(dataStartOffset, dataStartOffset + byteCount)
    }

    @Synchronized
    fun disconnect() {
        connected = false
    }

    private fun nextSequence(): Int {
        sequence = (sequence + 1) and 0xFFFF
        return sequence
    }

    private fun s7Header(type: Int, seq: Int, paramLength: Int, dataLength: Int): ByteArray =
        byteArrayOf(0x32, type.toByte(), 0, 0) + u16(seq) + u16(paramLength) + u16(dataLength)

    private fun u16(value: Int): ByteArray =
        byteArrayOf(((value shr 8) and 0xFF).toByte(), (value and 0xFF).toByte())

    private fun u8(value: Byte): Int = value.toInt() and 0xFF
    private fun u16At(data: ByteArray, offset: Int): Int =
        (u8(data[offset]) shl 8) or u8(data[offset + 1])
}
