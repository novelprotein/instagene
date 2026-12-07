package org.instagene.core.integration

import org.instagene.core.io.Fasta
import org.instagene.core.sequence.Seq
import org.instagene.core.sequence.SeqKind
import java.nio.file.Files

data class Cap3AssemblyResult(val contigs: List<Seq>, val unassembledReads: List<Seq>)

/** Runs the optional CAP3 program against locally supplied sequencing reads. */
object Cap3Assembly {
    fun assemble(
        reads: List<Seq>,
        cancellationRequested: () -> Boolean = { false },
        executable: String? = null,
    ): Cap3AssemblyResult {
        require(reads.size >= 2 && reads.all { it.kind == SeqKind.DNA && it.length > 0 }) {
            "Choose at least two non-empty DNA reads."
        }
        val tool = ExternalTools.CATALOG.first { it.id == "cap3" }
        val path = ExternalTools.locate(executable ?: tool.executable)
            ?: error("CAP3 is unavailable. Install it and put it on PATH (${tool.installHint}).")
        val directory = Files.createTempDirectory("instagene-cap3-").toFile()
        try {
            val input = directory.resolve("reads.fa")
            input.writeText(Fasta.writeAll(reads.mapIndexed { index, read -> read.copy(name = "read_${index + 1}") }))
            val result = ToolProcessRunner.run(tool, listOf(path, input.name), null, directory, 120, cancellationRequested)
            require(result.succeeded) { result.stderr.ifBlank { "CAP3 exited with code ${result.exitCode}." } }
            fun readOutput(suffix: String): List<Seq> =
                directory.resolve("${input.name}.cap.$suffix").takeIf { it.isFile }?.readText()
                    ?.takeIf { it.isNotBlank() }?.let { Fasta.parseAll(it) }.orEmpty()
            val contigs = readOutput("contigs")
            val singlets = readOutput("singlets")
            require(contigs.isNotEmpty() || singlets.isNotEmpty()) { "CAP3 produced no contigs or unassembled reads." }
            return Cap3AssemblyResult(contigs, singlets)
        } finally {
            directory.deleteRecursively()
        }
    }
}
