package org.instagene.core

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.instagene.core.integration.Cap3Assembly
import org.instagene.core.integration.UniProtClient
import org.instagene.core.io.SnapGeneImport
import org.instagene.core.sequence.Seq
import org.instagene.core.sequence.SeqKind
import org.instagene.core.sequence.SequenceIdentity
import org.instagene.core.sequence.Topology
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ExternalImportTest {
    @Test
    @EnabledIfEnvironmentVariable(named = "INSTAGENE_SNAPGENE_TEST_FIXTURE", matches = ".+")
    fun importsIndependentlyGeneratedSnapGeneFixtureWithoutChangingSource() {
        val fixture = File(System.getenv("INSTAGENE_SNAPGENE_TEST_FIXTURE"))
        val expectedSha = "4812fccc232c3d3b7874e70b92e2bf252d9cb2052d98e7f90348b73c03877e11"
        assertEquals(expectedSha, SequenceIdentity.sourceSha256(fixture))
        val sequence = SnapGeneImport.read(fixture).sequence
        assertEquals(10, sequence.length)
        assertEquals(Topology.CIRCULAR, sequence.topology)
        assertEquals(listOf(2 to 10, 0 to 2), sequence.features.single().segments.map { it.start to it.end })
        assertEquals(expectedSha, SequenceIdentity.sourceSha256(fixture))
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "INSTAGENE_CHECK_UNIPROT", matches = "1")
    fun importsLiveUniProtAccession() {
        val protein = UniProtClient().fetchProtein("P69905")
        assertEquals(SeqKind.PROTEIN, protein.kind)
        assertEquals("P69905", protein.metadata["SOURCE_ACCESSION"])
        assertEquals("UniProtKB", protein.metadata["SOURCE_DATABASE"])
        assertEquals(142, protein.length)
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "INSTAGENE_CAP3_TEST_EXECUTABLE", matches = ".+")
    fun assemblesSyntheticReadsWithInstalledCap3() {
        val random = kotlin.random.Random(23)
        val bases = buildString { repeat(160) { append("ACGT"[random.nextInt(4)]) } }
        val reads = listOf(Seq(bases = bases.take(110)), Seq(bases = bases.drop(50)))
        val result = Cap3Assembly.assemble(reads, executable = System.getenv("INSTAGENE_CAP3_TEST_EXECUTABLE"))
        val contig = result.contigs.single()
        assertEquals(bases.length, contig.length)
        assertTrue(reads.all { contig.bases.contains(it.bases) } ||
            reads.all { contig.bases.contains(org.instagene.core.sequence.Alphabet.reverseComplement(it.bases)) })
    }

    @Test
    fun cap3ImportsContigsAndUnassembledReadsFromItsOutputFiles() {
        val root = Files.createTempDirectory("instagene-cap3-fixture").toFile()
        try {
            val windows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
            val tool = root.resolve(if (windows) "cap3-fixture.cmd" else "cap3-fixture").apply {
                if (windows) {
                    writeText("@echo off\r\n> \"%~1.cap.contigs\" echo ^>Contig1\r\n>> \"%~1.cap.contigs\" echo ACGTACGT\r\n" +
                        "> \"%~1.cap.singlets\" echo ^>read_2\r\n>> \"%~1.cap.singlets\" echo TGCA\r\n")
                } else {
                    writeText("#!/bin/sh\nprintf '>Contig1\\nACGTACGT\\n' > \"\$1.cap.contigs\"\n" +
                        "printf '>read_2\\nTGCA\\n' > \"\$1.cap.singlets\"\n")
                    assertTrue(setExecutable(true))
                }
            }
            val reads = listOf(Seq(bases = "ACGTACGT"), Seq(bases = "TGCA"))
            val result = Cap3Assembly.assemble(reads, executable = tool.absolutePath)
            assertEquals("Contig1", result.contigs.single().name)
            assertEquals("ACGTACGT", result.contigs.single().bases)
            assertEquals("TGCA", result.unassembledReads.single().bases)
        } finally {
            root.listFiles().orEmpty().forEach { it.delete() }
            root.delete()
        }
    }

    @Test
    fun usesUniProtKbAndFallsBackToUniParcOnlyOnMissingEntry() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/uniprotkb/P12345.fasta") { exchange ->
            val bytes = ">sp|P12345|TEST\nMKWV\n".encodeToByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/uniprotkb/Q12345.fasta") { exchange ->
            exchange.sendResponseHeaders(404, -1)
            exchange.close()
        }
        server.createContext("/uniparc/search") { exchange ->
            val bytes = ">UPI0000000001\nACGT\n".encodeToByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val client = UniProtClient("http://127.0.0.1:${server.address.port}")
            assertEquals("UniProtKB", client.fetchProtein("p12345").metadata["SOURCE_DATABASE"])
            val archived = client.fetchProtein("Q12345")
            assertEquals("UniParc", archived.metadata["SOURCE_DATABASE"])
            assertEquals("Q12345", archived.metadata["SOURCE_ACCESSION"])
            assertEquals(SeqKind.PROTEIN, archived.kind)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun cap3MissingExecutableExplainsHowToEnableIt() {
        val root = Files.createTempDirectory("instagene-cap3-test").toFile()
        try {
            val reads = listOf(Seq(bases = "ACGT"), Seq(bases = "TGCA"))
            val error = assertFailsWith<IllegalStateException> {
                Cap3Assembly.assemble(reads, executable = root.resolve("missing-cap3").absolutePath)
            }
            assertTrue(error.message.orEmpty().contains("CAP3 is unavailable"))
            assertTrue(error.message.orEmpty().contains("PATH"))
        } finally {
            root.delete()
        }
    }
}
