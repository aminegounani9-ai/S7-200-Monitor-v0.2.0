package com.s7monitor.core.program

import com.s7monitor.core.plc.PlcAddress

data class Instruction(val line: Int, val mnemonic: String, val operands: List<String>, val comment: String)

data class Network(val number: Int, val title: String, val comments: List<String>, val instructions: List<Instruction>)

data class ProgramBlock(val name: String, val kind: String, val title: String, val networks: List<Network>)

data class Hint(val block: String, val network: Int, val instruction: Instruction)

data class Reference(val address: String, val block: String, val network: Int, val line: Int, val mnemonic: String, val writes: Boolean)

/**
 * A program exported from STEP 7-Micro/WIN with File > Export (.awl). This is the user's own
 * source file. It is not read from the PLC, and nothing proves it matches the running program.
 */
class AwlProgram(val blocks: List<ProgramBlock>) {
    val references: List<Reference> by lazy {
        blocks.flatMap { block ->
            block.networks.flatMap { network ->
                network.instructions.flatMap { instruction ->
                    instruction.operands.mapIndexedNotNull { index, operand ->
                        val address = normalise(operand) ?: return@mapIndexedNotNull null
                        Reference(
                            address, block.name, network.number, instruction.line, instruction.mnemonic,
                            writes(instruction, index)
                        )
                    }
                }
            }
        }
    }

    /**
     * Instructions a program uses to keep a trace of the past: clock reads, counters, interval
     * timers, tables and data logs. They show where to look, not what is stored.
     */
    fun historyHints(): List<Hint> = blocks.flatMap { block ->
        block.networks.flatMap { network ->
            network.instructions.filter {
                it.mnemonic in KEEPS_HISTORY || it.mnemonic == "CALL" && DATA_LOG.matches(it.operands.firstOrNull().orEmpty())
            }.map { Hint(block.name, network.number, it) }
        }
    }

    /** Uses of each address, in natural order: I0.2 before I0.10. */
    fun crossReference(filter: String = ""): Map<String, List<Reference>> {
        val wanted = filter.trim()
        return references.filter { it.address.contains(wanted, ignoreCase = true) }
            .groupBy { it.address }
            .toSortedMap(compareBy({ it.takeWhile(Char::isLetter) }, { offset(it) }, { it }))
    }

    private fun offset(address: String): Int {
        val parts = address.dropWhile { !it.isDigit() }.split('.')
        return (parts[0].toIntOrNull() ?: 0) * 8 + (parts.getOrNull(1)?.toIntOrNull() ?: 0)
    }

    companion object {
        private val BLOCK_START = Regex("^(ORGANIZATION_BLOCK|SUBROUTINE_BLOCK|INTERRUPT_BLOCK)\\s+(.+)$", RegexOption.IGNORE_CASE)
        private val NETWORK = Regex("^NETWORK\\s*(\\d*)\\s*(?://\\s*(.*))?$", RegexOption.IGNORE_CASE)
        private val KEEPS_HISTORY = setOf("TODR", "TODRX", "CTU", "CTD", "CTUD", "BITIM", "CITIM", "ATT")
        private val DATA_LOG = Regex("DAT\\d+_WRITE.*", RegexOption.IGNORE_CASE)
        private val WRITES_FIRST = setOf("=", "=I", "S", "SI", "R", "RI", "TON", "TOF", "TONR", "CTU", "CTD", "CTUD")
        private val INCREMENTS = setOf("INCB", "INCW", "INCD", "DECB", "DECW", "DECD")
        private val WRITES_SECOND = Regex("^(MOV|BM|[+\\-*/][IDR]$|MUL|DIV|AND[BWD]|OR[BWD]|XOR[BWD]|INV|[A-Z]+_|ATCH).*")

        fun isAwl(text: String): Boolean = text.lineSequence().any { BLOCK_START.matches(it.trim()) }

        fun parse(text: String): AwlProgram {
            val blocks = mutableListOf<ProgramBlock>()
            var name = ""
            var kind = ""
            var title = ""
            var networks = mutableListOf<Network>()
            var number = 0
            var networkTitle = ""
            var comments = mutableListOf<String>()
            var instructions = mutableListOf<Instruction>()
            var inCode = false

            fun endNetwork() {
                if (number > 0) networks += Network(number, networkTitle, comments, instructions)
                number = 0
                comments = mutableListOf()
                instructions = mutableListOf()
            }

            text.lineSequence().forEachIndexed { index, raw ->
                val line = raw.trim()
                val start = BLOCK_START.matchEntire(line)
                val network = if (inCode) NETWORK.matchEntire(line) else null
                when {
                    start != null -> {
                        kind = start.groupValues[1].uppercase()
                        name = start.groupValues[2].trim()
                        title = ""
                        networks = mutableListOf()
                        inCode = false
                    }
                    kind.isEmpty() || line.isEmpty() -> Unit
                    line.startsWith("END_", ignoreCase = true) -> {
                        endNetwork()
                        blocks += ProgramBlock(name, kind, title, networks)
                        kind = ""
                        inCode = false
                    }
                    line.startsWith("TITLE", ignoreCase = true) && !inCode ->
                        title = line.substringAfter('=', "").trim()
                    line.equals("BEGIN", ignoreCase = true) -> inCode = true
                    network != null -> {
                        endNetwork()
                        number = network.groupValues[1].toIntOrNull() ?: (networks.size + 1)
                        networkTitle = network.groupValues[2].trim()
                    }
                    !inCode || number == 0 -> Unit
                    line.startsWith("//") -> comments += line.removePrefix("//").trim()
                    else -> instructions += instruction(index + 1, line)
                }
            }
            return AwlProgram(blocks)
        }

        private fun instruction(line: Int, text: String): Instruction {
            val code = text.substringBefore("//").trim().trimEnd(';')
            val comment = if ("//" in text) text.substringAfter("//").trim() else ""
            val parts = code.split(Regex("\\s+"), limit = 2)
            val operands = parts.getOrNull(1)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            return Instruction(line, parts[0].uppercase(), operands, comment)
        }

        /** The address an operand names, or null for constants and symbols. */
        private fun normalise(operand: String): String? =
            PlcAddress.parse(operand.removePrefix("&").removePrefix("*"))?.toString()

        private fun writes(instruction: Instruction, operand: Int): Boolean = when {
            instruction.operands[operand].startsWith("&") -> false
            instruction.mnemonic in WRITES_FIRST || instruction.mnemonic in INCREMENTS -> operand == 0
            WRITES_SECOND.matches(instruction.mnemonic) -> operand == 1
            else -> false
        }
    }
}
