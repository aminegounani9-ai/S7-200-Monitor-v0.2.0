package com.s7monitor.core.s7

/** Carries one S7 request to the PLC and returns its answer. */
interface PduLink {
    fun exchange(pdu: ByteArray): ByteArray
}
