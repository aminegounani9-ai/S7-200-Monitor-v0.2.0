package com.s7monitor.core

import com.s7monitor.core.history.*
import com.s7monitor.core.plc.DataType
import com.s7monitor.core.plc.MemoryArea
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class OnPeriodsTest {
    private fun signal(time: Long, new: String, evidence: Evidence = Evidence.SEEN) =
        PlcEvent(time, 1, "PLC", EventCategory.OUTPUT, "Q0.0", "", new, evidence.detail)
    private fun online(time: Long) = PlcEvent(time, 1, "PLC", EventCategory.CONNECTION, newValue = "ONLINE")
    private fun lost(time: Long) = PlcEvent(time, 1, "PLC", EventCategory.CONNECTION, oldValue = "ONLINE", newValue = "LOST")
    private fun stopped(time: Long) = PlcEvent(time, 1, "PLC", EventCategory.MONITORING)
    private fun periods(vararg events: PlcEvent) = onPeriods(events.asSequence(), "Q0.0")

    @Test fun observedPeriodIsExact() {
        assertEquals(
            listOf(OnPeriod(10, true, 25, true), OnPeriod(30, true, null, false)),
            periods(online(1), signal(10, "1"), signal(25, "0"), signal(30, "1"))
        )
    }

    @Test fun interruptionIsNotCounted() {
        val result = periods(online(1), signal(10, "1"), lost(20), online(50), signal(60, "0"))
        assertEquals(listOf(OnPeriod(10, true, 20, false), OnPeriod(50, false, 60, true)), result)
        assertEquals(20, result.sumOf { it.duration(100) })
    }

    @Test fun signalThatWentOffDuringTheInterruptionDoesNotResume() = assertEquals(
        listOf(OnPeriod(10, true, 20, false)),
        periods(online(1), signal(10, "1"), lost(20), online(50), signal(51, "0", Evidence.AFTER_GAP))
    )

    @Test fun stateAtTheFirstReadingHasNoExactStart() = assertEquals(
        listOf(OnPeriod(2, false, 40, false)),
        periods(online(1), signal(2, "1", Evidence.FIRST_READ), stopped(40))
    )
}

class OnTimePerDayTest {
    private val zone = ZoneId.of("Africa/Algiers")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    @Test fun splitsAtMidnightAndCountsUntilNow() {
        val periods = listOf(
            OnPeriod(at("2026-12-24T23:00:00"), true, at("2026-12-25T01:30:00"), true),
            OnPeriod(at("2026-12-25T10:00:00"), true, null, false)
        )
        val hour = 3_600_000L
        assertEquals(
            listOf(LocalDate.of(2026, 12, 25) to hour * 5 / 2, LocalDate.of(2026, 12, 24) to hour),
            onTimePerDay(periods, at("2026-12-25T11:00:00"), zone).toList()
        )
    }
}

class PlcJournalTest {
    // 2002-12-25 was a Wednesday, which READ_RTC stores as 4.
    private val date = bytes(0x02, 0x12, 0x25, 0x14, 0x30, 0x00, 0x00, 0x04)
    private val next = bytes(0x02, 0x12, 0x26, 0x06, 0x05, 0x59, 0x00, 0x05)

    @Test fun decodesOnlyRealDates() {
        assertEquals(LocalDateTime.of(2002, 12, 25, 14, 30, 0), PlcDate.decode(date))
        assertNull(PlcDate.decode(ByteArray(8)))
        assertNull(PlcDate.decode(bytes(0x02, 0x02, 0x30, 0, 0, 0, 0, 1)))
        assertNull(PlcDate.decode(bytes(0x02, 0x0A, 0x01, 0, 0, 0, 0, 1)))
        assertNull(PlcDate.decode(date.copyOf(5)))
    }

    @Test fun decodesRecordsAndSkipsEmptySlots() {
        val layout = JournalLayout(100, 10, 3, 8, DataType.WORD)
        val entries = layout.decode(date + bytes(0, 7) + ByteArray(10) + next + bytes(0xFF, 0xFF))
        assertEquals(
            listOf(JournalEntry(LocalDateTime.of(2002, 12, 25, 14, 30, 0), "7"), JournalEntry(LocalDateTime.of(2002, 12, 26, 6, 5, 59), "65535 (-1)")),
            entries
        )
    }

    @Test fun refusesImpossibleLayouts() {
        listOf<() -> Unit>(
            { JournalLayout(0, 5, 1) }, { JournalLayout(10_235, 8, 1) }, { JournalLayout(0, 10, 0) },
            { JournalLayout(0, 10, 1, 4) }, { JournalLayout(0, 10, 1, 8, DataType.DWORD) }
        ).forEach { assertThrows(IllegalArgumentException::class.java) { it() } }
    }

    @Test fun findsEvenlySpacedDates() {
        val memory = ByteArray(300)
        date.copyInto(memory, 50)
        next.copyInto(memory, 60)
        date.copyInto(memory, 70)
        date.copyInto(memory, 200)
        assertEquals(listOf(JournalLayout(50, 10, 3), JournalLayout(200, 8, 1)), JournalLayout.find(memory, 2030))
        assertTrue(JournalLayout.find(memory, 2001).isEmpty())
        memory[57] = 3 // wrong day of the week
        assertEquals(listOf(JournalLayout(60, 10, 2), JournalLayout(200, 8, 1)), JournalLayout.find(memory, 2030))
        assertTrue(JournalLayout.find(ByteArray(10240) { it.toByte() }, 2030).isEmpty())
    }
}
