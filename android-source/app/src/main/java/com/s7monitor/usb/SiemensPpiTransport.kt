package com.s7monitor.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager

/**
 * Experimental low-level transport for Siemens 6ES7 972-0CB20-0XA0.
 *
 * This claims the discovered bulk interface and exposes byte-stream I/O.
 * It deliberately does not guess undocumented adapter control requests,
 * baud-rate programming, token ownership, or issue PLC commands.
 */
class SiemensPpiTransport(
    private val usbManager: UsbManager,
    private val device: UsbDevice
) : AutoCloseable {
    private var connection: UsbDeviceConnection? = null
    private var usbInterface: UsbInterface? = null
    private var input: UsbEndpoint? = null
    private var output: UsbEndpoint? = null

    val isOpen: Boolean get() = connection != null

    @Synchronized
    fun open(): Result<Unit> = runCatching {
        check(device.vendorId == 0x0908 && device.productId == 0x0004) {
            "Unsupported USB identity: expected Siemens 0908:0004"
        }
        check(usbManager.hasPermission(device)) { "USB permission not granted" }
        val candidate = (0 until device.interfaceCount)
            .map { device.getInterface(it) }
            .firstOrNull { intf ->
                (0 until intf.endpointCount).map { intf.getEndpoint(it) }
                    .any { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_IN } &&
                (0 until intf.endpointCount).map { intf.getEndpoint(it) }
                    .any { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_OUT }
            } ?: error("No bulk IN/OUT interface found")

        val opened = usbManager.openDevice(device) ?: error("Android could not open USB device")
        if (!opened.claimInterface(candidate, true)) {
            opened.close()
            error("Could not claim Siemens USB interface")
        }
        usbInterface = candidate
        input = (0 until candidate.endpointCount).map { candidate.getEndpoint(it) }
            .first { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_IN }
        output = (0 until candidate.endpointCount).map { candidate.getEndpoint(it) }
            .first { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_OUT }
        connection = opened
    }

    /**
     * Reads currently available bytes. A timeout returns an empty byte array;
     * it is not interpreted as a PLC response or a disconnected PLC.
     */
    @Synchronized
    fun read(timeoutMs: Int = 250, maxBytes: Int = 256): ByteArray {
        require(maxBytes in 1..4096)
        val conn = connection ?: error("USB transport is not open")
        val ep = input ?: error("USB IN endpoint unavailable")
        val buffer = ByteArray(maxBytes)
        val count = conn.bulkTransfer(ep, buffer, buffer.size, timeoutMs)
        return if (count > 0) buffer.copyOf(count) else ByteArray(0)
    }

    /**
     * Raw adapter write primitive. Callers must only send validated,
     * documented protocol frames. No write/force/programming functions exist.
     */
    @Synchronized
    fun write(frame: ByteArray, timeoutMs: Int = 500): Int {
        require(frame.isNotEmpty() && frame.size <= 4096)
        val conn = connection ?: error("USB transport is not open")
        val ep = output ?: error("USB OUT endpoint unavailable")
        return conn.bulkTransfer(ep, frame, frame.size, timeoutMs)
    }

    @Synchronized
    override fun close() {
        val conn = connection ?: return
        try { usbInterface?.let { conn.releaseInterface(it) } } finally {
            conn.close()
            connection = null
            usbInterface = null
            input = null
            output = null
        }
    }
}

/** PROFIBUS-style frame parser/builder used by the S7-200 PPI layer. */
object PpiFrameCodec {
    const val SD1 = 0x10
    const val SD2 = 0x68
    const val SD3 = 0xA2
    const val ACK = 0xE5
    const val END = 0x16

    data class Frame(
        val start: Int,
        val destination: Int,
        val source: Int,
        val control: Int,
        val payload: ByteArray
    )

    /** Build an SD2 frame. This only encodes bytes; it does not grant token ownership. */
    fun encodeSd2(destination: Int, source: Int, control: Int, payload: ByteArray): ByteArray {
        require(destination in 0..126 && source in 0..126 && control in 0..255)
        val length = 3 + payload.size + 1 // DA + SA + FC + payload + FCS
        require(length in 4..255)
        val body = ByteArray(3 + payload.size)
        body[0] = destination.toByte()
        body[1] = source.toByte()
        body[2] = control.toByte()
        payload.copyInto(body, 3)
        val checksum = body.fold(0) { acc, byte -> (acc + (byte.toInt() and 0xFF)) and 0xFF }
        return byteArrayOf(
            SD2.toByte(), length.toByte(), length.toByte(), SD2.toByte()
        ) + body + byteArrayOf(checksum.toByte(), END.toByte())
    }

    /** Parse one complete SD2 frame and verify its repeated length and checksum. */
    fun decodeSd2(bytes: ByteArray): Frame? {
        if (bytes.size < 9 || (bytes[0].toInt() and 0xFF) != SD2) return null
        val length = bytes[1].toInt() and 0xFF
        if ((bytes[2].toInt() and 0xFF) != length ||
            (bytes[3].toInt() and 0xFF) != SD2 ||
            bytes.size != length + 6 ||
            (bytes.last().toInt() and 0xFF) != END) return null
        val body = bytes.copyOfRange(4, bytes.size - 2)
        val checksum = body.fold(0) { acc, byte -> (acc + (byte.toInt() and 0xFF)) and 0xFF }
        if (checksum != (bytes[bytes.size - 2].toInt() and 0xFF) || body.size < 3) return null
        return Frame(
            start = SD2,
            destination = body[0].toInt() and 0xFF,
            source = body[1].toInt() and 0xFF,
            control = body[2].toInt() and 0xFF,
            payload = body.copyOfRange(3, body.size)
        )
    }
}
