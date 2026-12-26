package com.s7monitor.core

import com.s7monitor.core.adapter.*
import com.s7monitor.core.ppi.PpiFrameCodec
import org.junit.Assert.*
import org.junit.Test

class AdapterFrameTest {
    /** Constant messages published in libnodave, not produced by this code. */
    @Test fun matchesPublishedShortFrames() {
        assertEquals("7E FC 9B CD 7E", AdapterFrameCodec.encodeShort(0xFC).toHex())
        assertEquals("7E CA 2E 99 7E", AdapterFrameCodec.encodeShort(0xCA).toHex())
    }

    @Test fun crcMatchesX25CheckValue() =
        assertEquals(0x906E, AdapterFrameCodec.crc16("123456789".toByteArray()))

    @Test fun reassemblesFramesFromAnySplit() {
        val payload = ByteArray(200) { it.toByte() } // contains 7E
        val stream = AdapterFrameCodec.encodeShort(0xCE) + AdapterFrameCodec.encodeData(0x22, payload)
        for (size in listOf(1, 3, 64, 500)) {
            val assembler = AdapterFrameAssembler()
            val frames = mutableListOf<AdapterFrame>()
            stream.toList().chunked(size).forEach { part ->
                assembler.append(part.toByteArray())
                while (true) frames += assembler.next() ?: break
            }
            assertEquals(AdapterFrame.Short(0xCE), frames[0])
            assertArrayEquals(payload, (frames[1] as AdapterFrame.Data).payload)
            assertEquals(0, assembler.discardedBytes)
        }
    }

    @Test fun skipsDamagedFrameAndRecovers() {
        val bad = AdapterFrameCodec.encodeData(0x11, bytes(1, 2, 3, 4)).also { it[5] = 0x55 }
        val assembler = AdapterFrameAssembler()
        assembler.append(bytes(0, 9) + bad + AdapterFrameCodec.encodeData(0x22, bytes(7)))
        assertArrayEquals(bytes(7), (assembler.next() as AdapterFrame.Data).payload)
        assertTrue(assembler.discardedBytes > 0)
        assertNull(assembler.next())
    }
}

class PpiFrameTest {
    /** Poll telegram as published for PPI: 10 02 00 5C 5E 16. */
    @Test fun encodesPoll() = assertEquals("10 02 00 5C 5E 16", PpiFrameCodec.encodeSd1(2, 0, 0x5C).toHex())

    /** Published "read VB100" request (cnblogs.com/zym0805, 2011). */
    @Test fun matchesPublishedReadRequest() {
        val wire = hexToBytes("68 1B 1B 68 02 00 6C 32 01 00 00 00 00 00 0E 00 00 04 01 12 0A 10 02 00 01 00 01 84 00 03 20 8B 16")
        val frame = PpiFrameCodec.decodeSd2(wire)!!
        assertEquals(2, frame.destination)
        assertArrayEquals(wire, PpiFrameCodec.encodeSd2(2, 0, 0x6C, frame.payload))
        wire[20] = 0
        assertNull(PpiFrameCodec.decodeSd2(wire))
    }
}

class PcAdapterSessionTest {
    private val monitor = LinkMonitor()
    private val adapter = SimulatedAdapter()
    private fun session(config: BusConfig = BusConfig()) = PcAdapterSession(adapter, config, monitor, timeoutMs = 60, adapterTimeoutMs = 60)

    /** Bytes written out from the S7-200 settings published in mpi-s7. */
    @Test fun sendsPublishedS7200Configuration() {
        session(BusConfig(BusSpeed.KBPS_19_2, 2, 1)).openAdapter()
        val data = adapter.received.filter { it.size > 5 }
        assertEquals("7E FC 9B CD 7E", adapter.received[0].toHex())
        assertEquals("01 0D 02", data[0].copyOfRange(4, 7).toHex())
        assertEquals(
            "01 03 02 64 00 2C 01 25 00 3C 00 16 00 00 0A 01 01 0F 01 01 00 03 C9 FF 00 01 00 0C 00 14 00 3C 00 00 00",
            data[1].copyOfRange(4, 39).toHex()
        )
        assertEquals(listOf(0x00, 0x11), data.map { it[1].u8() })
    }

    @Test fun numbersAndConfirmationsStayInStepPastTheWrap() {
        val session = session().apply { openAdapter(); connectPlc() }
        repeat(20) { session.exchange(hexToBytes("32 01 00 00 00 01 00 08 00 00 F0 00 00 01 00 01 00 F0")) }
        session.close()
        assertEquals(0, adapter.violations)
        assertEquals("7E CA 2E 99 7E", adapter.received.last().toHex())
    }

    @Test fun returnsTheKeepAlive() {
        adapter.demandsKeepAlive = true
        session().openAdapter()
        assertTrue(adapter.received.any { it.toHex() == "7E 8A " + AdapterFrameCodec.encodeShort(0x8A).copyOfRange(2, 5).toHex() })
    }

    @Test fun triesTheSecondSettingWhenNoStationIsFound() {
        adapter.configurationAnswers += "E=031A"
        session().openAdapter()
        assertEquals(0xC0, adapter.received.last { it.size == 42 }[26].u8())
    }

    @Test fun configurationErrorsNameTheFaultyLayer() {
        adapter.configurationAnswers += listOf("E=031A", "E=031A")
        assertEquals(LinkLayer.PLC, assertThrows(LinkException::class.java) { session().openAdapter() }.layer)
        adapter.configurationAnswers += "E=0311"
        val error = assertThrows(LinkException::class.java) { session().openAdapter() }
        assertEquals(LinkLayer.ADAPTER, error.layer)
        assertTrue(error.message!!, "E=0311 (hardware defective)" in error.message!!)
    }

    @Test fun leftoverSessionIsEndedFirst() {
        for (answer in listOf(0xF8, 0x89, 0x98)) {
            adapter.received.clear()
            adapter.wakeAnswer = answer
            session().apply { openAdapter(); connectPlc() }
            assertEquals("7E CA 2E 99 7E", adapter.received[1].toHex())
        }
    }

    @Test fun silentAdapterIsAdapterFault() {
        adapter.silent = true
        val error = assertThrows(LinkTimeoutException::class.java) { session().openAdapter() }
        assertEquals(LinkLayer.ADAPTER, error.layer)
    }

    @Test fun absentPlcIsPlcFault() {
        adapter.plcPresent = false
        val session = session().apply { openAdapter() }
        assertEquals(LinkLayer.PLC, assertThrows(LinkException::class.java) { session.connectPlc() }.layer)
    }

    @Test fun acknowledgesAnswers() {
        val session = session().apply { openAdapter(); connectPlc() }
        session.exchange(hexToBytes("32 01 00 00 00 01 00 08 00 00 F0 00 00 01 00 01 00 F0"))
        val ack = adapter.received.last()
        assertEquals("04 82 00 0C 07 14 B0 01 01", ack.copyOfRange(4, 13).toHex())
    }

    @Test fun refusesWritesBeforeTransmitting() {
        val session = session().apply { openAdapter(); connectPlc() }
        val sent = adapter.received.size
        assertThrows(ReadOnlyViolationException::class.java) {
            session.exchange(hexToBytes("32 01 00 00 00 01 00 01 00 00 05"))
        }
        assertEquals(sent, adapter.received.size)
    }
}
