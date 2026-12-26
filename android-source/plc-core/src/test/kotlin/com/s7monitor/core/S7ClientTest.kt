package com.s7monitor.core

import com.s7monitor.core.adapter.*
import com.s7monitor.core.plc.*
import com.s7monitor.core.s7.*
import org.junit.Assert.*
import org.junit.Test

class S7ClientTest {
    private val monitor = LinkMonitor()
    private val adapter = SimulatedAdapter()
    private fun client(): S7Client {
        val session = PcAdapterSession(adapter, BusConfig(), monitor, timeoutMs = 60)
        session.openAdapter()
        session.connectPlc()
        return S7Client(session, monitor).apply { setup() }
    }

    /** Request body compared with the published "read VB100" telegram. */
    @Test fun readRequestMatchesPublishedBytes() {
        var sent = ByteArray(0)
        val link = object : PduLink {
            override fun exchange(pdu: ByteArray): ByteArray {
                sent = pdu
                val reference = pdu.copyOfRange(4, 6)
                return if (pdu[10].u8() == 0xF0) bytes(0x32, 3, 0, 0) + reference + bytes(0, 8, 0, 0, 0, 0, 0xF0, 0, 0, 1, 0, 1, 0, 240)
                else bytes(0x32, 3, 0, 0) + reference + bytes(0, 2, 0, 5, 0, 0, 4, 1, 0xFF, 4, 0, 8, 0x22)
            }
        }
        val value = S7Client(link, monitor).apply { setup() }.read(PlcAddress.parse("VB100")!!)
        assertEquals("04 01 12 0A 10 02 00 01 00 01 84 00 03 20", sent.copyOfRange(10, sent.size).toHex())
        assertEquals("22", value.hex)
    }

    @Test fun copiesTheProgramBlockAndClosesTheSession() {
        val block = ByteArray(250) { it.toByte() }
        adapter.program = block
        assertArrayEquals(block, client().readBlock(PlcBlock.PROGRAM))
        assertFalse(adapter.uploadOpen)
    }

    @Test fun protectedProgramIsReportedAsRefused() {
        val client = client()
        val error = assertThrows(S7ErrorException::class.java) { client.readBlock(PlcBlock.PROGRAM) }
        assertTrue(error.message!!, "protection" in error.message!!)
        adapter.memory[MemoryArea.INPUTS.code] = ByteArray(16)
        assertEquals(1, client.readRange(MemoryArea.INPUTS, 0, 1).size)
    }

    @Test fun readsAnAreaUpToWhereTheCpuEnds() {
        adapter.memory[MemoryArea.VARIABLES.code] = ByteArray(5120)
        val client = client()
        assertEquals(5120, client.readAvailable(MemoryArea.VARIABLES).size)
        assertThrows(S7ErrorException::class.java) { client.readAvailable(MemoryArea.MARKERS) }
    }

    @Test fun readsInputsAndSplitsLargeRanges() {
        adapter.memory[0x81] = bytes(0x05, 0x80)
        adapter.memory[0x84] = ByteArray(10240) { (it * 7).toByte() }
        val client = client()
        assertArrayEquals(bytes(0x05, 0x80), client.readRange(MemoryArea.INPUTS, 0, 2))
        assertArrayEquals(adapter.memory[0x84]!!.copyOfRange(3, 1004), client.readRange(MemoryArea.VARIABLES, 3, 1001))
        assertEquals(true, client.read(PlcAddress.parse("I0.2")!!).bit)
        assertEquals(false, client.read(PlcAddress.parse("I0.1")!!).bit)
    }

    @Test fun respectsSmallPdu() {
        adapter.pduLength = 64
        adapter.memory[0x84] = ByteArray(300) { it.toByte() }
        assertEquals(300, client().readRange(MemoryArea.VARIABLES, 0, 300).size)
    }

    @Test fun readsAnalogAndTimer() {
        adapter.memory[0x06] = bytes(0, 0, 0x12, 0x34)
        adapter.memory[0x1F] = bytes(0, 0, 0, 9)
        val client = client()
        assertEquals("12 34", client.read(PlcAddress.parse("AIW2")!!).hex)
        assertEquals("00 09", client.read(PlcAddress.parse("T1")!!).hex)
    }

    @Test fun refusalIsReportedAndLinkStaysHealthy() {
        adapter.memory[0x84] = ByteArray(10)
        val client = client()
        val error = assertThrows(S7ErrorException::class.java) { client.readRange(MemoryArea.VARIABLES, 100, 4) }
        assertEquals(5, error.code)
        assertEquals(100, monitor.stats().qualityPercent)
    }

    @Test fun damagedAnswerIsNeverReturnedAsData() {
        adapter.memory[0x81] = ByteArray(16)
        val client = client()
        adapter.corruptNext = true
        assertThrows(LinkTimeoutException::class.java) { client.readRange(MemoryArea.INPUTS, 0, 16) }
        assertEquals(1, monitor.stats().timeouts)
    }

    @Test fun staleAnswerIsRejected() {
        val link = object : PduLink {
            override fun exchange(pdu: ByteArray) = hexToBytes("32 03 00 00 00 63 00 08 00 00 00 00 F0 00 00 01 00 01 00 F0")
        }
        assertThrows(LinkException::class.java) { S7Client(link, monitor).setup() }
    }

    @Test fun cpuMode() {
        val client = client()
        assertEquals(CpuMode.RUN, client.readCpuMode())
        adapter.modeByte = 0x03
        assertEquals(CpuMode.STOP, client.readCpuMode())
        adapter.modeByte = 0x00
        assertEquals(CpuMode.UNKNOWN, client.readCpuMode())
        adapter.modeByte = null
        assertThrows(S7ErrorException::class.java) { client.readCpuMode() }
    }
}

class ReadOnlyGuardTest {
    private fun job(vararg parameters: Int) =
        bytes(0x32, 1, 0, 0, 0, 1) + u16Bytes(parameters.size) + bytes(0, 0) + bytes(*parameters)

    @Test fun onlyReadFunctionsPass() {
        for (function in 0..255) {
            assertEquals("function $function", function == 0x04 || function == 0xF0, S7ReadOnlyGuard.isAllowed(job(function, 1)))
        }
    }

    @Test fun blocksOtherUserData() {
        // Clock setting (G 02) and S7-200 force (48 0E) as published in libnodave.
        for (hex in listOf("32 07 00 00 00 01 00 08 00 00 00 01 12 04 11 47 02 00", "32 07 00 00 00 01 00 0C 00 00 00 01 12 08 12 48 0E 00 00 00 00 00")) {
            assertFalse(S7ReadOnlyGuard.isAllowed(hexToBytes(hex)))
        }
    }

    @Test fun uploadPassesOnlyForTheProgramAndDataBlocks() {
        fun start(name: String) = job(*intArrayOf(0x1D, 0, 0, 0, 0, 0, 0, 0, 9), *name.map { it.code }.toIntArray())
        assertTrue(S7ReadOnlyGuard.isAllowed(start("_0800001A")))
        assertTrue(S7ReadOnlyGuard.isAllowed(start("_0A00001A")))
        assertFalse("system block", S7ReadOnlyGuard.isAllowed(start("_0B00000A")))
        assertFalse("destination P", S7ReadOnlyGuard.isAllowed(start("_0800001P")))
        for (function in listOf(0x1E, 0x1F)) assertTrue(S7ReadOnlyGuard.isAllowed(job(function, 0, 0, 0, 0, 0, 0, 7)))
        // Download 1A-1C, control 28 and stop 29 in the shape of an upload step.
        for (function in listOf(0x05, 0x1A, 0x1B, 0x1C, 0x28, 0x29)) assertFalse(S7ReadOnlyGuard.isAllowed(job(function, 0, 0, 0, 0, 0, 0, 7)))
        assertFalse(S7ReadOnlyGuard.isAllowed(job(0x1E, 0, 0, 0, 0, 0, 0, 7) + bytes(1)))
    }

    @Test fun blocksTrailingBytesAndDataInReads() {
        assertFalse(S7ReadOnlyGuard.isAllowed(job(0x04, 1) + bytes(0x05)))
        assertFalse(S7ReadOnlyGuard.isAllowed(hexToBytes("32 01 00 00 00 01 00 02 00 01 04 01 FF")))
    }
}

class PlcAddressTest {
    @Test fun parsesSiemensNotation() {
        for (text in listOf("I0.0", "Q15.7", "M31.7", "VW100", "VD10236", "SMB34", "SM0.5", "AIW4", "AQW0", "T37", "C255", "S0.1")) {
            assertEquals(text, PlcAddress.parse(text.lowercase()).toString())
        }
        assertEquals("I0.3", PlcAddress.parse("E0.3").toString())
        assertEquals("QB1", PlcAddress.parse("AB1").toString())
    }

    @Test fun rejectsInvalid() {
        for (text in listOf("", "I0.8", "I16.0", "VD10237", "AIW3", "AIB2", "T256", "X1.0", "V", "123", "M99999")) {
            assertNull(text, PlcAddress.parse(text))
        }
    }

    @Test fun formatsValues() {
        val value = PlcValue(PlcAddress.parse("VW0")!!, bytes(0xFF, 0xFE), 0)
        assertEquals("65534 (-2)", value.decimal)
        assertEquals("11111111 11111110", value.binary)
    }

    @Test fun listsBlocksButNotTheSystemBlock() {
        fun list(type: String) = S7ReadOnlyGuard.isAllowed(
            hexToBytes("32 07 00 00 00 01 00 08 00 06 00 01 12 04 11 43 02 00 FF 09 00 02") + type.toByteArray()
        )
        assertTrue(S7ReadOnlyGuard.isAllowed(hexToBytes("32 07 00 00 00 01 00 08 00 04 00 01 12 04 11 43 01 00 0A 00 00 00")))
        assertTrue(list("08"))
        assertFalse(list("0B"))
    }
}
