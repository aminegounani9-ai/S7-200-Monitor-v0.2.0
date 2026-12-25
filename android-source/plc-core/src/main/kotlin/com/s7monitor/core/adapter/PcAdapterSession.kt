package com.s7monitor.core.adapter

import com.s7monitor.core.LinkException
import com.s7monitor.core.LinkLayer
import com.s7monitor.core.LinkMonitor
import com.s7monitor.core.LinkTimeoutException
import com.s7monitor.core.TraceEntry
import com.s7monitor.core.bytes
import com.s7monitor.core.s7.PduLink
import com.s7monitor.core.s7.S7ReadOnlyGuard
import com.s7monitor.core.toHex
import com.s7monitor.core.u8

/** Bus speeds the adapter accepts, with the code used in its configuration message. */
enum class BusSpeed(val code: Int, val label: String) {
    KBPS_9_6(0, "9.6 kbit/s"),
    KBPS_19_2(1, "19.2 kbit/s"),
    KBPS_187_5(2, "187.5 kbit/s")
}

data class BusConfig(
    val speed: BusSpeed = BusSpeed.KBPS_187_5,
    val plcStation: Int = 2,
    val localStation: Int = 0
) {
    init {
        require(plcStation in 0..126) { "PLC station must be 0..126" }
        // The adapter is configured with a highest station address of 31.
        require(localStation in 0..31) { "Local station must be 0..31" }
        require(plcStation != localStation) { "PLC and local station must differ" }
    }
}

/**
 * Host side of the PC Adapter USB protocol: wake the adapter, configure the bus, open a
 * connection to one PLC, then exchange S7 requests.
 *
 * Message contents follow libnodave's "MPI3" transport, in MPI bus mode. They are proven there
 * with S7-300/400. Operation with an S7-200 CPU 226 is NOT validated. See docs/PROTOCOL.md.
 *
 * Not thread safe: use it from one communication thread.
 */
class PcAdapterSession(
    private val port: UsbBulkPort,
    private val config: BusConfig,
    private val monitor: LinkMonitor,
    private val timeoutMs: Int = 1000
) : PduLink {
    private val assembler = AdapterFrameAssembler()
    private var sequence = 0
    private var messageNumber = 0
    private var remoteReference = 0
    private var adapterReady = false
    private var plcConnected = false

    /** Text returned by the adapter to the configuration message, if it was printable. */
    var adapterIdentity: String? = null
        private set

    val discardedBytes: Long get() = assembler.discardedBytes

    /** Wakes and configures the adapter. Nothing is addressed to the PLC here. */
    fun openAdapter() {
        synchroniseSequence()
        sendData(
            bytes(
                0x01, 0x03, 0x02, 0x17, 0x00, 0x9F, 0x01, 0x3C, 0x00, 0x90, 0x01, 0x14, 0x00,
                0x00, 0x05, config.speed.code, config.localStation, 0x1F, 0x05, 0x01, 0x01, 0x03, 0x80
            )
        )
        val reply = receiveData("bus configuration", LinkLayer.ADAPTER).payload
        if (reply.size < 3 || reply[0].u8() != 0x01 || reply[1].u8() != 0x03) {
            throw LinkException(LinkLayer.ADAPTER, "Adapter rejected the bus configuration: ${reply.toHex()}")
        }
        val text = String(reply, 3, reply.size - 3, Charsets.ISO_8859_1).trim()
        adapterIdentity = text.takeIf { it.isNotEmpty() && it.all { c -> c in ' '..'~' } }
        sendData(if (text.startsWith("E=0330")) bytes(0x01, 0x0C, 0x02) else bytes(0x01, 0x08, 0x02))
        receiveData("adapter start", LinkLayer.ADAPTER)
        adapterReady = true
    }

    /** Opens the transport connection to the PLC. Success here proves a station answered. */
    fun connectPlc() {
        check(adapterReady) { "Adapter is not configured" }
        sendData(
            bytes(
                0x04, 0x82 or config.plcStation, 0x00, 0x0D, 0x00, LOCAL_REFERENCE, 0xE0, 0x04, 0x00, 0x80,
                0x00, 0x02, 0x00, 0x02, 0x01, 0x00, 0x01, 0x00
            )
        )
        val reply = receiveData("PLC connection", LinkLayer.PLC).payload
        if (reply.size < 7 || reply[6].u8() != 0xD0) {
            throw LinkException(
                LinkLayer.PLC,
                "No connection to station ${config.plcStation}. Adapter answered: ${reply.toHex()}"
            )
        }
        remoteReference = reply[5].u8()
        sendData(prefix() + bytes(0x05, 0x01))
        receiveData("connection acknowledgement", LinkLayer.PLC)
        messageNumber = 0
        plcConnected = true
    }

    override fun exchange(pdu: ByteArray): ByteArray {
        check(plcConnected) { "PLC is not connected" }
        S7ReadOnlyGuard.requireAllowed(pdu)
        val number = messageNumber
        messageNumber = if (messageNumber == 0xFF) 1 else messageNumber + 1
        sendData(prefix() + bytes(0xF1, number) + pdu)
        repeat(MAX_FRAMES_PER_REPLY) {
            val frame = receiveData("S7 answer", LinkLayer.PLC)
            val payload = frame.payload
            if (payload.size > 8 && payload[6].u8() == 0xF1) {
                sequence = frame.control
                sendAcknowledgement(payload[7].u8())
                return payload.copyOfRange(8, payload.size)
            }
        }
        throw LinkException(LinkLayer.PLC, "No S7 answer in $MAX_FRAMES_PER_REPLY adapter messages")
    }

    /** Releases the PLC connection and the bus. Errors are ignored: the cable may be gone. */
    fun close() {
        if (plcConnected) attempt {
            sendData(
                bytes(0x04, 0x82 or config.plcStation, 0x00, 0x0C, remoteReference, LOCAL_REFERENCE, 0x80)
            )
            receiveData("PLC disconnection", LinkLayer.PLC)
        }
        plcConnected = false
        if (adapterReady) attempt {
            sendData(bytes(0x01, 0x04, 0x02))
            receiveData("adapter release", LinkLayer.ADAPTER)
        }
        adapterReady = false
    }

    private fun attempt(block: () -> Unit) {
        try {
            block()
        } catch (error: LinkException) {
            monitor.info("Ignored while closing: ${error.message}")
        }
    }

    private fun prefix() =
        bytes(0x04, 0x80 or config.plcStation, 0x80, 0x0C, remoteReference, LOCAL_REFERENCE)

    /**
     * Agrees a starting frame number. The adapter keeps its counter across USB sessions, so it can
     * answer "ready", "already in sequence n" or "busy, reset first".
     */
    private fun synchroniseSequence() {
        assembler.clear()
        repeat(MAX_SYNC_ATTEMPTS) {
            write(AdapterFrameCodec.encodeShort(0xFC))
            when (val control = receiveShort()) {
                null, 0xCA -> Unit
                0xCE -> { sequence = 0x77; return }
                0x8A -> { sequence = 0x00; return }
                0x8B -> { sequence = 0x22; return }
                0x8C -> { sequence = 0x33; return }
                0x8D -> { sequence = 0x44; return }
                0xF8 -> { write(AdapterFrameCodec.encodeShort(0xCA)); receiveShort() }
                else -> throw LinkException(
                    LinkLayer.ADAPTER, "Unknown adapter wake-up answer 0x%02X".format(control)
                )
            }
        }
        throw LinkTimeoutException(LinkLayer.ADAPTER, "Adapter did not answer the wake-up message")
    }

    private fun sendData(payload: ByteArray) {
        sequence += 0x11
        if (sequence >= 0x88) sequence = 0
        write(AdapterFrameCodec.encodeData(sequence, payload))
    }

    private fun sendAcknowledgement(number: Int) =
        write(AdapterFrameCodec.encodeData((sequence + 1) and 0xFF, prefix() + bytes(0xB0, 0x01, number)))

    private fun write(frame: ByteArray) {
        monitor.frame(TraceEntry.Direction.TX, frame)
        port.write(frame, timeoutMs)
    }

    private fun receiveShort(): Int? {
        val deadline = deadline()
        while (true) {
            when (val frame = receive(deadline) ?: return null) {
                is AdapterFrame.Short -> return frame.control
                is AdapterFrame.Data -> monitor.info("Skipped data left over from an earlier session")
            }
        }
    }

    /** Waits for the next data frame. Short frames in between only acknowledge ours. */
    private fun receiveData(step: String, layer: LinkLayer): AdapterFrame.Data {
        val deadline = deadline()
        while (true) {
            val frame = receive(deadline) ?: throw LinkTimeoutException(layer, "Timeout waiting for $step")
            if (frame is AdapterFrame.Data) return frame
        }
    }

    private fun receive(deadline: Long): AdapterFrame? {
        while (true) {
            assembler.next()?.let { return it }
            val remaining = (deadline - System.nanoTime()) / 1_000_000
            if (remaining <= 0) return null
            val chunk = port.read(remaining.toInt().coerceAtLeast(1))
            if (chunk.isNotEmpty()) {
                monitor.frame(TraceEntry.Direction.RX, chunk)
                assembler.append(chunk)
            }
        }
    }

    private fun deadline() = System.nanoTime() + timeoutMs * 1_000_000L

    private companion object {
        const val LOCAL_REFERENCE = 0x14
        const val MAX_SYNC_ATTEMPTS = 5
        const val MAX_FRAMES_PER_REPLY = 5
    }
}
