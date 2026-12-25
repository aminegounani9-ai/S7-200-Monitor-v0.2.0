package com.s7monitor.usb.link

import android.app.PendingIntent
import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import com.s7monitor.core.LinkException
import com.s7monitor.core.LinkLayer
import com.s7monitor.core.adapter.UsbBulkPort

const val SIEMENS_VENDOR_ID = 0x0908
const val PC_ADAPTER_PRODUCT_ID = 0x0004

enum class UsbStatus { ABSENT, NO_PERMISSION, READY }

/** Finds and opens the adapter. Tests replace it. */
interface AdapterSource {
    fun status(): UsbStatus
    fun describe(): String?
    fun requestPermission(answer: PendingIntent)
    fun open(): UsbBulkPort
}

class AndroidAdapterSource(context: Context) : AdapterSource {
    private val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager

    private fun device(): UsbDevice? =
        manager.deviceList.values.firstOrNull { it.vendorId == SIEMENS_VENDOR_ID && it.productId == PC_ADAPTER_PRODUCT_ID }

    override fun status(): UsbStatus {
        val device = device() ?: return UsbStatus.ABSENT
        return if (manager.hasPermission(device)) UsbStatus.READY else UsbStatus.NO_PERMISSION
    }

    override fun requestPermission(answer: PendingIntent) {
        device()?.let { manager.requestPermission(it, answer) }
    }

    override fun open(): UsbBulkPort =
        AndroidUsbPort.open(manager, device() ?: throw LinkException(LinkLayer.USB, "Adapter not plugged in"))

    override fun describe(): String? = device()?.let { device ->
        buildString {
            appendLine("${device.manufacturerName ?: "?"} ${device.productName ?: "?"}")
            appendLine("VID %04X  PID %04X".format(device.vendorId, device.productId))
            for (i in 0 until device.interfaceCount) {
                val item = device.getInterface(i)
                for (e in 0 until item.endpointCount) {
                    val endpoint = item.getEndpoint(e)
                    appendLine("IF%d EP 0x%02X type %d, %d bytes".format(i, endpoint.address, endpoint.type, endpoint.maxPacketSize))
                }
            }
        }.trim()
    }
}

/** The adapter's bulk endpoints, claimed for this application. */
class AndroidUsbPort private constructor(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val input: UsbEndpoint,
    private val output: UsbEndpoint
) : UsbBulkPort {
    // Whole packets only: see UsbBulkPort.read.
    private val buffer = ByteArray(input.maxPacketSize * 8)

    override fun write(data: ByteArray, timeoutMs: Int) {
        val sent = connection.bulkTransfer(output, data, data.size, timeoutMs)
        if (sent != data.size) throw LinkException(LinkLayer.USB, "USB write failed ($sent of ${data.size} bytes)")
    }

    /** Android reports a timeout and an unplugged cable the same way; the engine checks presence. */
    override fun read(timeoutMs: Int): ByteArray {
        val count = connection.bulkTransfer(input, buffer, buffer.size, timeoutMs)
        return if (count > 0) buffer.copyOf(count) else ByteArray(0)
    }

    override fun close() {
        connection.releaseInterface(usbInterface)
        connection.close()
    }

    companion object {
        fun open(manager: UsbManager, device: UsbDevice): AndroidUsbPort {
            if (!manager.hasPermission(device)) throw LinkException(LinkLayer.USB, "USB permission not granted")
            for (index in 0 until device.interfaceCount) {
                val candidate = device.getInterface(index)
                val bulk = (0 until candidate.endpointCount).map { candidate.getEndpoint(it) }
                    .filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
                val input = bulk.firstOrNull { it.direction == UsbConstants.USB_DIR_IN } ?: continue
                val output = bulk.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: continue
                val connection = manager.openDevice(device)
                    ?: throw LinkException(LinkLayer.USB, "Android could not open the adapter")
                if (!connection.claimInterface(candidate, true)) {
                    connection.close()
                    throw LinkException(LinkLayer.USB, "Could not claim the adapter interface")
                }
                return AndroidUsbPort(connection, candidate, input, output)
            }
            throw LinkException(LinkLayer.USB, "No bulk interface found on the adapter")
        }
    }
}
