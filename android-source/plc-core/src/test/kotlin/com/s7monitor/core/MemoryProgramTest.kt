package com.s7monitor.core

import com.s7monitor.core.history.MemoryProgram
import com.s7monitor.core.history.onTimePerDay
import com.s7monitor.core.plc.MemoryArea
import com.s7monitor.core.program.AwlProgram
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.time.LocalDateTime
import java.time.ZoneOffset

/** Runs the delivered .awl file in a small interpreter, then reads its memory as the application does. */
class MemoryProgramTest {
    private class Plc(var clock: LocalDateTime) {
        val memory = ByteArray(MemoryArea.VARIABLES.size)
        private val v = ByteBuffer.wrap(memory)
        private val program = AwlProgram.parse(File("../../plc-program/memorisation-s7-200.awl").readText())
        private var firstScan = true
        private var second = false
        private var edge = false
        var input = false

        private fun offset(address: String): Int {
            if (address.startsWith("*")) return v.getInt(offset(address.drop(1)))
            require(Regex("&?V[BWD]\\d+").matches(address)) { address }
            return address.filter { it.isDigit() }.toInt()
        }

        private fun word(text: String): Int = when {
            text.startsWith("16#") -> text.drop(3).toInt(16).toShort().toInt()
            text[0] == 'V' -> v.getShort(offset(text)).toInt()
            else -> text.toInt()
        }

        private fun bit(address: String): Boolean = when (address) {
            "SM0.0" -> true
            "SM0.1" -> firstScan
            "SM0.5" -> second
            "I0.0" -> input
            else -> address.drop(1).split('.').let { (byte, bit) -> memory[byte.toInt()].toInt() shr bit.toInt() and 1 == 1 }
        }

        private fun setBit(address: String, on: Boolean) {
            val (byte, bit) = address.drop(1).split('.').map { it.toInt() }
            memory[byte] = (if (on) memory[byte].toInt() or (1 shl bit) else memory[byte].toInt() and (1 shl bit).inv()).toByte()
        }

        private fun run(block: String) {
            for (network in program.blocks.single { it.name.endsWith(":$block") }.networks) {
                var flow = false
                for (step in network.instructions) {
                    val o = step.operands
                    when (step.mnemonic) {
                        "LD" -> flow = bit(o[0])
                        "LDN" -> flow = !bit(o[0])
                        "A" -> flow = flow && bit(o[0])
                        "AN" -> flow = flow && !bit(o[0])
                        "LDW<>" -> flow = word(o[0]) != word(o[1])
                        "LDW>=" -> flow = word(o[0]) >= word(o[1])
                        "EU" -> { val before = edge; edge = flow; flow = flow && !before }
                        "=" -> setBit(o[0], flow)
                        else -> if (flow) act(step.mnemonic, o)
                    }
                }
            }
        }

        private fun act(mnemonic: String, o: List<String>) {
            when (mnemonic) {
                "S" -> setBit(o[0], true)
                "R" -> setBit(o[0], false)
                "MOVW" -> v.putShort(offset(o[1]), word(o[0]).toShort())
                "MOVD" -> v.putInt(offset(o[1]), offset(o[0]))
                "INCW" -> v.putShort(offset(o[0]), (word(o[0]) + 1).toShort())
                "INCD" -> v.putInt(offset(o[0]), v.getInt(offset(o[0])) + 1)
                "ITD" -> v.putInt(offset(o[1]), word(o[0]))
                "*D" -> v.putInt(offset(o[1]), v.getInt(offset(o[1])) * o[0].toInt())
                "+D" -> v.putInt(offset(o[1]), v.getInt(offset(o[1])) + v.getInt(offset(o[0])))
                "BMB" -> memory.copyOfRange(offset(o[0]), offset(o[0]) + o[2].toInt()).copyInto(memory, offset(o[1]))
                "FILL" -> repeat(o[2].toInt()) { v.putShort(offset(o[1]) + 2 * it, word(o[0]).toShort()) }
                "TODR" -> clock.run { listOf(year - 2000, monthValue, dayOfMonth, hour, minute, second, 0, dayOfWeek.value % 7 + 1) }
                    .forEachIndexed { i, part -> memory[offset(o[0]) + i] = (part / 10 * 16 + part % 10).toByte() }
                "CALL" -> run(o[0])
                else -> error("Not simulated: $mnemonic")
            }
        }

        private fun scan() { run("OB1"); firstScan = false }

        fun run(seconds: Int, on: Boolean) = repeat(seconds) {
            input = on
            clock = clock.plusSeconds(1)
            second = true
            repeat(3) { scan() }
            second = false
            repeat(3) { scan() }
        }

        /** V memory is kept without power. The rest starts again. */
        fun powerCut(minutes: Long) { firstScan = true; edge = false; clock = clock.plusMinutes(minutes) }

        val header get() = MemoryProgram.header(memory.copyOfRange(MemoryProgram.START, MemoryProgram.START + MemoryProgram.HEADER))
        val journal get() = MemoryProgram.JOURNAL.let { it.decode(memory.copyOfRange(it.start, it.start + it.length)) }
    }

    private val noon = LocalDateTime.of(2026, 12, 26, 12, 0, 0)

    @Test fun countsRunsAndStops() {
        val plc = Plc(noon)
        assertNull(plc.header)
        plc.run(10, false)
        plc.run(90, true)
        plc.run(30, false)
        plc.run(60, true)
        assertEquals(MemoryProgram.Header(150, 2, true, noon.plusSeconds(190)), plc.header)
        val runs = MemoryProgram.periods(plc.journal, ZoneOffset.UTC)
        assertEquals(listOf(90_000L), runs.map { it.duration(0) })
        assertEquals(noon.plusSeconds(131), MemoryProgram.openStart(plc.journal))
    }

    @Test fun aPowerCutEndsTheRunAtTheLastSecondSeen() {
        val plc = Plc(noon)
        plc.run(100, true)
        plc.powerCut(60)
        plc.run(5, false)
        assertEquals(100L, plc.header!!.runSeconds)
        val run = MemoryProgram.periods(plc.journal, ZoneOffset.UTC).single()
        assertEquals(99_000L, run.duration(0))
        assertEquals(false, run.endExact)
        assertEquals(99_000L, onTimePerDay(listOf(run), 0, ZoneOffset.UTC).values.single())
    }

    @Test fun theJournalStartsAgainAfterAHundredRecords() {
        val plc = Plc(noon)
        repeat(60) { plc.run(2, true); plc.run(3, false) }
        assertEquals(60L, plc.header!!.starts)
        assertEquals(120L, plc.header!!.runSeconds)
        val entries = plc.journal.sortedBy { it.time }
        assertEquals(100, entries.size)
        assertEquals(50, MemoryProgram.periods(entries, ZoneOffset.UTC).size)
    }

    @Test fun nothingOutsideItsOwnMemoryIsWritten() {
        val plc = Plc(noon)
        val used = MemoryProgram.START until 10_100
        plc.memory.indices.forEach { plc.memory[it] = 0x55 }
        repeat(60) { plc.run(2, true); plc.run(1, false) }
        assertEquals(emptyList<Int>(), plc.memory.indices.filter { it !in used && plc.memory[it] != 0x55.toByte() })
        assertEquals(60L, plc.header!!.starts)
    }
}
