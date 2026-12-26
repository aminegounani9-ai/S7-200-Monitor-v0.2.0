package com.s7monitor.core.s7

import com.s7monitor.core.ReadOnlyViolationException
import com.s7monitor.core.u16
import com.s7monitor.core.u8

/**
 * Last check before a request leaves the phone. Only these requests can pass: setup
 * communication, read variable, read system status list, list blocks, and the three steps that copy the
 * program or data block out of the CPU. Write, force, RUN/STOP, clock, password, block delete and
 * program download requests are refused whichever code built them.
 */
object S7ReadOnlyGuard {
    private const val SETUP = 0xF0
    private const val READ_VARIABLE = 0x04
    private const val UPLOAD_START = 0x1D
    private const val UPLOAD_NEXT = 0x1E
    private const val UPLOAD_END = 0x1F
    private val READ_STATUS_LIST = listOf(0x00, 0x01, 0x12, 0x04, 0x11, 0x44, 0x01, 0x00)

    fun requireAllowed(pdu: ByteArray) {
        if (!isAllowed(pdu)) throw ReadOnlyViolationException("Request blocked: not a read-only S7 request")
    }

    fun isAllowed(pdu: ByteArray): Boolean {
        if (pdu.size < 11 || pdu[0].u8() != 0x32) return false
        val parameterLength = pdu.u16(6)
        val dataLength = pdu.u16(8)
        if (parameterLength == 0 || pdu.size != 10 + parameterLength + dataLength) return false
        return when (pdu[1].u8()) {
            0x01 -> dataLength == 0 && (pdu[10].u8() in listOf(SETUP, READ_VARIABLE) || isUpload(pdu.copyOfRange(10, pdu.size)))
            0x07 -> isInformation(pdu.copyOfRange(10, 10 + parameterLength), pdu.copyOfRange(10 + parameterLength, pdu.size))
            else -> false
        }
    }

    private fun isInformation(parameters: ByteArray, data: ByteArray): Boolean =
        parameters.map { it.u8() } == READ_STATUS_LIST ||
            parameters.contentEquals(PlcBlock.LIST_TYPES) && data.contentEquals(PlcBlock.NO_DATA) ||
            parameters.contentEquals(PlcBlock.LIST_OF_TYPE) && PlcBlock.entries.any { data.contentEquals(it.listData()) }

    private fun isUpload(parameters: ByteArray): Boolean = when (parameters[0].u8()) {
        UPLOAD_START -> PlcBlock.entries.any { parameters.contentEquals(it.startRequest()) }
        UPLOAD_NEXT, UPLOAD_END -> parameters.size == 8 && (1..6).all { parameters[it].u8() == 0 }
        else -> false
    }
}
