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
    /** Factory setting of an S7-200 port. */
    val speed: BusSpeed = BusSpeed.KBPS_9_6,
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
 * Behaviour follows the open source library mpi-s7, written for this adapter (0908:0004), with its
 * S7-200 bus settings. libnodave describes the same frames. Neither is Siemens documentation, and
 * this code is NOT validated with a CPU 226 yet. See docs/PROTOCOL.md.
 *
 * Not thread safe: use it from one communication thread.
 */
class PcAdapterSession(
    private val port: UsbBulkPort,
    private val config: BusConfig,
    private val monitor: LinkMonitor,
    private val timeoutMs: Int = 1000,
    /** The adapter restarts its bus side when configured, which can take longer than a PLC answer. */
    private val adapterTimeoutMs: Int = maxOf(timeoutMs, 6000)
) : PduLink {
    private val assembler = AdapterFrameAssembler()
    /** Number of our next data frame, and of the next one expected from the adapter. Both run from 0 to 7. */
    private var sending = 0
    private var expecting = 0
    private var dataSeen = false
    private var lastConfirmation: Int? = null
    private var messageNumber = 0
    private var remoteReference = 0
    private var awake = false
    private var adapterReady = false
    private var plcConnected = false

    /** Everything received since the last adapter command, to make adapter faults readable. */
    private var heard = ByteArray(0)

    /** Version given by the adapter. */
    var adapterIdentity: String? = null
        private set

    val discardedBytes: Long get() = assembler.discardedBytes

    /**
     * Wakes the adapter, asks its version and configures the bus for an S7-200. No PLC request is
     * sent, but the adapter joins the bus.
     */
    fun openAdapter() {
        wake()
        adapterIdentity = command("version", bytes(0x01, 0x0D, 0x02))
        var answer = command("bus configuration", configuration(FLAGS))
        if (answer == NO_STATION) answer = command("bus configuration", configuration(FLAGS_SECOND_TRY))
        if (answer.startsWith("E=")) {
            val meaning = CONFIGURATION_ERRORS[answer] ?: "unknown code"
            throw LinkException(
                if (answer == NO_STATION) LinkLayer.PLC else LinkLayer.ADAPTER,
                "Adapter $adapterIdentity refused the bus configuration: $answer ($meaning)"
            )
        }
        monitor.info("Adapter $adapterIdentity, configuration answer $answer")
        adapterReady = true
    }

    /** Sends one adapter command and returns the text of its answer. */
    private fun command(step: String, message: ByteArray): String {
        heard = ByteArray(0)
        sendData(message)
        val reply = receiveData(step, LinkLayer.ADAPTER, adapterTimeoutMs)
        if (reply.size < 3 || reply[0] != message[0] || reply[1] != message[1] || reply[2].u8() != 0x20) {
            throw LinkException(LinkLayer.ADAPTER, "Unexpected adapter answer to $step: ${reply.toHex()}")
        }
        return String(reply, 3, reply.size - 3, Charsets.ISO_8859_1).filter { it in ' '..'~' }.trim()
    }

    /** Bus settings of an S7-200 network (PPI). Times are in bit times, low byte first. */
    private fun configuration(flags: Int): ByteArray {
        val highestStation = maxOf(15, config.plcStation, config.localStation)
        return bytes(
            0x01, 0x03, 0x02,
            0x64, 0x00, // target rotation time
            0x2C, 0x01, // slot time
            0x25, 0x00, // idle time 1
            0x3C, 0x00, // idle time 2
            0x16, 0x00, // ready time
            0x00, // quiet time
            0x0A, // gap factor
            config.speed.code, config.localStation, highestStation,
            0x01, // retry limit
            0x01,
            0x00, // bus type: PPI. MPI is 1.
            0x03,
            flags,
            0xFF, // profile, then its fixed settings
            0x00, 0x01, 0x00, 0x0C, 0x00, 0x14, 0x00, 0x3C, 0x00, 0x00, 0x00
        )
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
        val reply = receiveData("PLC connection", LinkLayer.PLC)
        if (reply.size < 7 || reply[6].u8() != 0xD0) {
            throw LinkException(
                LinkLayer.PLC,
                "No connection to station ${config.plcStation}. Adapter answered: ${reply.toHex()}"
            )
        }
        remoteReference = reply[5].u8()
        sendData(prefix() + bytes(0x05, 0x01))
        val confirmation = receiveData("connection acknowledgement", LinkLayer.PLC)
        if (confirmation.size < 7 || confirmation[6].u8() != 0x05) {
            throw LinkException(LinkLayer.PLC, "Connection not confirmed. Adapter answered: ${confirmation.toHex()}")
        }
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
            val payload = receiveData("S7 answer", LinkLayer.PLC)
            when (if (payload.size > 6) payload[6].u8() else -1) {
                0xF1 -> if (payload.size > 8) {
                    sendData(prefix() + bytes(0xB0, 0x01, payload[7].u8()))
                    return payload.copyOfRange(8, payload.size)
                }
                0xB0 -> if (payload.size > 7 && payload[7].u8() != 0x01) {
                    throw LinkException(LinkLayer.PLC, "The request was not delivered: ${payload.toHex()}")
                }
                0x80 -> {
                    plcConnected = false
                    throw LinkException(LinkLayer.PLC, "The PLC connection was closed: ${payload.toHex()}")
                }
            }
        }
        throw LinkException(LinkLayer.PLC, "No S7 answer in $MAX_FRAMES_PER_REPLY adapter messages")
    }

    /** Answers the adapter's keep-alive messages. Call it about every second while no request is sent. */
    fun keepAlive() {
        val deadline = deadline(KEEP_ALIVE_MS)
        while (true) receive(deadline) ?: return
    }

    /**
     * Releases the PLC connection and the bus, then ends the adapter session: without that, the
     * next session starts in the middle of this one. Errors are ignored: the cable may be gone.
     */
    fun close() {
        if (plcConnected) attempt {
            sendData(prefix() + bytes(0x80))
            receiveData("PLC disconnection", LinkLayer.PLC)
        }
        plcConnected = false
        if (adapterReady) attempt {
            sendData(bytes(0x01, 0x04, 0x02))
            receiveData("adapter release", LinkLayer.ADAPTER)
        }
        adapterReady = false
        if (awake) attempt { endSession() }
        awake = false
    }

    private fun attempt(block: () -> Unit) {
        try {
            block()
        } catch (error: LinkException) {
            monitor.info("Ignored while closing: ${error.message}")
        }
    }

    private fun prefix() =
        bytes(0x04, 0x80 or config.plcStation, 0x00, 0x0C, remoteReference, LOCAL_REFERENCE)

    /** Starts a session with frame numbers at 0. Anything but "ready" is a leftover of an earlier session. */
    private fun wake() {
        assembler.clear()
        var last: Int? = null
        repeat(MAX_WAKE_ATTEMPTS) {
            write(AdapterFrameCodec.encodeShort(START_SESSION))
            awake = true
            val answer = receiveShort()
            if (answer == READY) {
                sending = 0
                expecting = 0
                dataSeen = false
                lastConfirmation = null
                return
            }
            if (answer != null) {
                last = answer
                endSession()
            }
        }
        last?.let { throw LinkException(LinkLayer.ADAPTER, "Adapter not ready, last wake-up answer 0x%02X".format(it)) }
        throw LinkTimeoutException(LinkLayer.ADAPTER, "Adapter did not answer the wake-up message")
    }

    private fun endSession() {
        write(AdapterFrameCodec.encodeShort(END_SESSION))
        receiveShort()
    }

    private fun sendData(payload: ByteArray) {
        write(AdapterFrameCodec.encodeData((sending shl 4) or expecting, payload))
        sending = (sending + 1) and 7
    }

    private fun write(frame: ByteArray) {
        monitor.frame(TraceEntry.Direction.TX, frame)
        port.write(frame, timeoutMs)
    }

    private fun receiveShort(): Int? {
        val deadline = deadline()
        while (true) {
            val frame = receive(deadline) ?: return null
            if (frame is AdapterFrame.Short) return frame.control
        }
    }

    /** Waits for the next data frame. */
    private fun receiveData(step: String, layer: LinkLayer, timeout: Int = timeoutMs): ByteArray {
        val deadline = deadline(timeout)
        while (true) {
            val frame = receive(deadline) ?: throw LinkTimeoutException(
                layer, "Timeout waiting for $step" + if (layer == LinkLayer.ADAPTER) ". Received: ${heard.toHex().ifEmpty { "nothing" }}" else ""
            )
            if (frame is AdapterFrame.Data) return frame.payload
        }
    }

    /** The next frame, after the confirmation the adapter needs for it. */
    private fun receive(deadline: Long): AdapterFrame? {
        while (true) {
            val frame = receiveFrame(deadline) ?: return null
            if (frame is AdapterFrame.Data) {
                val number = (frame.control ushr 4) and 7
                val repeated = dataSeen && number == ((expecting + 7) and 7)
                expecting = (number + 1) and 7
                write(AdapterFrameCodec.encodeShort(CONFIRM or expecting))
                if (repeated) continue
                dataSeen = true
            } else if (frame.control and 0xF8 == CONFIRM) {
                // The same confirmation twice is a keep-alive: the adapter wants it back.
                if (frame.control == lastConfirmation) write(AdapterFrameCodec.encodeShort(frame.control))
                lastConfirmation = frame.control
            }
            return frame
        }
    }

    private fun receiveFrame(deadline: Long): AdapterFrame? {
        while (true) {
            assembler.next()?.let { return it }
            val remaining = (deadline - System.nanoTime()) / 1_000_000
            if (remaining <= 0) return null
            val chunk = port.read(remaining.toInt().coerceAtLeast(1))
            if (chunk.isNotEmpty()) {
                monitor.frame(TraceEntry.Direction.RX, chunk)
                assembler.append(chunk)
                if (!adapterReady) heard = (heard + chunk).takeLast(MAX_HEARD).toByteArray()
            }
        }
    }

    private fun deadline(timeout: Int = timeoutMs) = System.nanoTime() + timeout * 1_000_000L

    private companion object {
        const val LOCAL_REFERENCE = 0x14
        const val START_SESSION = 0xFC
        const val END_SESSION = 0xCA
        const val READY = 0xCE
        const val CONFIRM = 0x88
        const val MAX_WAKE_ATTEMPTS = 5
        const val MAX_HEARD = 96
        const val KEEP_ALIVE_MS = 20

        const val FLAGS = 0xC9
        const val FLAGS_SECOND_TRY = 0xC0
        const val NO_STATION = "E=031A"
        val CONFIGURATION_ERRORS = mapOf(
            "E=0310" to "no hardware found", "E=0311" to "hardware defective", "E=0312" to "wrong parameter",
            "E=0313" to "wrong speed", "E=0314" to "wrong highest station", "E=0315" to "station address error",
            NO_STATION to "no station found on the bus", "E=0320" to "hardware fault", "E=0330" to "version conflict"
        )
        const val MAX_FRAMES_PER_REPLY = 5
    }
}
