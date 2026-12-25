package com.s7monitor.core.adapter

/** The two bulk endpoints of the adapter. Implemented with Android USB Host in the app. */
interface UsbBulkPort : AutoCloseable {
    /** Sends all of [data] or throws. */
    fun write(data: ByteArray, timeoutMs: Int)

    /**
     * Returns the bytes of one bulk transfer, or an empty array on timeout.
     * Implementations must always offer a buffer of at least one full USB packet:
     * a smaller buffer makes the host controller discard the rest of the packet.
     */
    fun read(timeoutMs: Int): ByteArray
}
