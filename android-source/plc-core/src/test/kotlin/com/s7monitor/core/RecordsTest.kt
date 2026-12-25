package com.s7monitor.core

import com.s7monitor.core.backup.*
import com.s7monitor.core.export.*
import com.s7monitor.core.history.ChangeDetector
import com.s7monitor.core.history.Evidence
import com.s7monitor.core.plc.MemoryArea
import com.s7monitor.core.program.AwlProgram
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

class ChangeDetectorTest {
    private val detector = ChangeDetector()

    @Test fun firstSampleOnlyGivesAStartingState() {
        val first = detector.update(MemoryArea.INPUTS, bytes(0b101))
        assertEquals(listOf("I0.0", "I0.2"), first.map { it.address })
        assertTrue(first.all { it.old == null && it.evidence == Evidence.FIRST_READ })
    }

    @Test fun firstSampleCorrectsStatesFromAnEarlierSession() {
        val known = mapOf("I0.0" to true, "I0.1" to true, "I0.2" to false)
        val first = ChangeDetector { known }.update(MemoryArea.INPUTS, bytes(0b110))
        assertEquals(listOf("I0.0" to false, "I0.2" to true), first.map { it.address to it.new })
        assertTrue(first.all { it.evidence == Evidence.WHILE_STOPPED })
    }

    @Test fun reportsEachBit() {
        detector.update(MemoryArea.INPUTS, bytes(0b0001, 0))
        val changes = detector.update(MemoryArea.INPUTS, bytes(0b0010, 0x80))
        assertEquals(listOf("I0.0", "I0.1", "I1.7"), changes.map { it.address })
        assertEquals(listOf(false, true, true), changes.map { it.new })
        assertTrue(detector.update(MemoryArea.INPUTS, bytes(0b0010, 0x80)).isEmpty())
    }

    @Test fun flagsOnlyTheFirstComparisonAfterAGap() {
        detector.update(MemoryArea.OUTPUTS, bytes(0))
        detector.markGap()
        assertEquals(Evidence.AFTER_GAP, detector.update(MemoryArea.OUTPUTS, bytes(1)).single().evidence)
        assertEquals(Evidence.SEEN, detector.update(MemoryArea.OUTPUTS, bytes(0)).single().evidence)
    }
}

class ExportTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun csvQuotesAndNeutralisesFormulas() {
        val output = ByteArrayOutputStream()
        CsvWriter.write(output, listOf("a", "b"), sequenceOf(listOf("x,\"y\"", "=1+1"), listOf("-5", "é")))
        assertEquals("\uFEFFa,b\r\n\"x,\"\"y\"\"\",'=1+1\r\n-5,é\r\n", output.toString("UTF-8"))
    }

    @Test fun workbookIsValidXml() {
        val file = folder.newFile("t.xlsx")
        file.outputStream().use { XlsxWriter.write(it, "I/O", listOf("h"), sequenceOf(listOf("<&\u0001é"))) }
        ZipFile(file).use { zip ->
            zip.entries().asSequence().forEach { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(zip.getInputStream(it)) }
            assertNotNull(zip.getEntry("xl/worksheets/sheet1.xml"))
        }
    }
}

class BackupArchiveTest {
    @get:Rule val folder = TemporaryFolder()
    private val info = BackupInfo(BackupKind.PARTIAL_DATA_EXPORT, 1234L, "Pompe é", "Ligne 1", notes = "a=b\nc")

    @Test fun roundTrip() {
        val file = folder.root.resolve("b.zip")
        BackupArchive.create(file, info, mapOf("V.bin" to ByteArray(5000) { it.toByte() }, "M.bin" to bytes(1)))
        assertEquals(info, BackupArchive.verify(file).info)
        assertEquals(listOf("M.bin", "V.bin"), BackupArchive.read(file).hashes.keys.toList())
        assertEquals(1, folder.root.list()!!.size)
    }

    @Test fun detectsAlteredData() {
        val good = folder.root.resolve("b.zip")
        BackupArchive.create(good, info, mapOf("M.bin" to bytes(1)))
        val bad = folder.root.resolve("bad.zip")
        ZipFile(good).use { zip ->
            java.util.zip.ZipOutputStream(bad.outputStream()).use { out ->
                zip.entries().asSequence().forEach {
                    out.putNextEntry(java.util.zip.ZipEntry(it.name))
                    out.write(if (it.name.endsWith("M.bin")) bytes(2) else zip.getInputStream(it).readBytes())
                }
            }
        }
        assertThrows(IntegrityException::class.java) { BackupArchive.verify(bad) }
    }

    @Test fun sha256KnownValue() = assertEquals(
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", BackupArchive.sha256("abc".byteInputStream())
    )
}

class AwlProgramTest {
    @Test fun pointsToInstructionsThatKeepHistory() {
        val program = AwlProgram.parse("""
            ORGANIZATION_BLOCK MAIN:OB1
            BEGIN
            Network 1
            LD SM0.0
            TODR VB1000
            CTU C5, 100
            CALL DAT0_WRITE, L0.0
            CALL SBR_0
            END_ORGANIZATION_BLOCK
        """)
        assertEquals(listOf("TODR", "CTU", "CALL"), program.historyHints().map { it.instruction.mnemonic })
    }

    private val source = """
        ORGANIZATION_BLOCK MAIN:OB1
        TITLE=Pump control
        BEGIN
        Network 1 // Start
        // hold circuit
        LD     I0.0
        O      Q0.1
        AN     I0.10
        =      Q0.1      // motor
        Network 2
        LD     SM0.0
        MOVW   AIW0, VW100
        TON    T37, 50
        MOVD   &VB200, VD300
        END_ORGANIZATION_BLOCK
        SUBROUTINE_BLOCK SBR_0:SBR0
        TITLE=
        BEGIN
        Network 1
        LD     I0.2
        S      M0.0, 1
        END_SUBROUTINE_BLOCK
    """.trimIndent()

    @Test fun parsesStructure() {
        assertTrue(AwlProgram.isAwl(source))
        val program = AwlProgram.parse(source)
        assertEquals(listOf("MAIN:OB1", "SBR_0:SBR0"), program.blocks.map { it.name })
        val network = program.blocks[0].networks[0]
        assertEquals("Start", network.title)
        assertEquals(listOf("hold circuit"), network.comments)
        assertEquals("motor", network.instructions.last().comment)
        assertEquals(2, program.blocks[0].networks.size)
    }

    @Test fun crossReferencesReadsAndWrites() {
        val uses = AwlProgram.parse(source).crossReference()
        assertEquals(listOf(false, true), uses["Q0.1"]!!.map { it.writes })
        assertTrue(uses["VW100"]!!.single().writes)
        assertFalse(uses["AIW0"]!!.single().writes)
        assertFalse(uses["VB200"]!!.single().writes)
        assertTrue(uses["T37"]!!.single().writes)
        assertTrue(uses["M0.0"]!!.single().writes)
        assertEquals(listOf("I0.0", "I0.2"), uses.keys.filter { it.startsWith("I") })
        assertEquals(setOf("T37"), AwlProgram.parse(source).crossReference("t3").keys)
    }
}
