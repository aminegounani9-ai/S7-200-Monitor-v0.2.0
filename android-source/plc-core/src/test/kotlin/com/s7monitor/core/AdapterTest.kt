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

    @Test fun sendsPublishedConfiguration() {
        session(BusConfig(BusSpeed.KBPS_19_2, 2, 1)).openAdapter()
        assertEquals("7E FC 9B CD 7E", adapter.received[0].toHex())
        assertEquals(
            "01 03 02 17 00 9F 01 3C 00 90 01 14 00 00 05 01 01 1F 05 01 01 03 80",
            adapter.received[1].copyOfRange(4, 27).toHex()
        )
        assertEquals(0, adapter.received[1][1].u8())
    }

    @Test fun resetsBusyAdapter() {
        adapter.wakeAnswer = 0xF8
        session().openAdapter()
        assertEquals("7E CA 2E 99 7E", adapter.received[1].toHex())
    }

    @Test fun continuesFromTheNumberTheAdapterExpects() {
        for (expected in 0..7) {
            adapter.received.clear()
            adapter.wakeAnswer = 0x88 or expected
            session().openAdapter()
            assertEquals(expected * 0x11, adapter.received[1][1].u8())
        }
    }

    /** Sequence seen on the owner's adapter on 2026-12-26: no answer to the configuration, then 89. */
    @Test fun recoversFromAnUnansweredConfiguration() {
        for (lost in 1..2) {
            adapter.wakeAnswer = 0xCE
            adapter.unansweredConfigurations = lost
            session().apply { openAdapter(); connectPlc(); close() }
        }
    }

    @Test fun adapterFaultShowsWhatWasReceived() {
        adapter.unansweredConfigurations = 99
        val error = assertThrows(LinkTimeoutException::class.java) { session().openAdapter() }
        assertEquals(LinkLayer.ADAPTER, error.layer)
        assertTrue(error.message!!, error.message!!.endsWith("Received: " + AdapterFrameCodec.encodeShort(0x89).toHex()))
    }

    @Test fun adapterCheckReportsAnswersAndSilence() {
        adapter.unansweredConfigurations = 1
        val lines = session().diagnoseAdapter(waitMs = 60).lines()
        assertTrue(lines[0], lines[0].startsWith("Version request: ") && "ANSWER 01 0D 20" in lines[0])
        assertTrue(lines[1], lines[1].endsWith("no answer in 60 ms"))
        // Only messages for the adapter itself: nothing starts the bus or addresses the PLC.
        val sent = adapter.received.filter { it.size > 5 }.map { it[4].u8() to it[5].u8() }
        assertEquals(listOf(0x01 to 0x0D, 0x01 to 0x03), sent)
    }

    @Test fun unknownWakeAnswerIsResetFirst() {
        adapter.wakeAnswer = 0x55
        session().openAdapter()
        assertEquals("7E CA 2E 99 7E", adapter.received[1].toHex())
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
        assertEquals("04 82 80 0C 07 14 B0 01 01", ack.copyOfRange(4, 13).toHex())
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
