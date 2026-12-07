package org.instagene.core.integration

import org.instagene.core.io.Fasta
import org.instagene.core.sequence.Seq
import org.instagene.core.sequence.SeqKind
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Locale

class UniProtClient(
    private val baseUrl: String = "https://rest.uniprot.org",
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NORMAL).build(),
) {
    fun fetchProtein(accession: String): Seq {
        val id = accession.trim().uppercase(Locale.ROOT)
        require(id.matches(Regex("[A-Z0-9]{6,10}(-[0-9]+)?"))) { "Enter a UniProtKB accession." }
        val knowledgebase = request("/uniprotkb/$id.fasta")
        val archived = knowledgebase.statusCode() in setOf(404, 410)
        val response = if (archived) request("/uniparc/search?query=$id&format=fasta&size=2") else knowledgebase
        require(response.statusCode() == 200) { "UniProt returned HTTP ${response.statusCode()} for $id." }
        require(response.body().trimStart().startsWith(">")) { "No FASTA entry returned for $id." }
        val seq = Fasta.parseAll(response.body()).singleOrNull()
        require(seq != null && seq.bases.isNotEmpty()) { "Expected one protein for $id. UniProt returned no unique match." }
        return seq.copy(
            kind = SeqKind.PROTEIN,
            metadata = seq.metadata + mapOf(
                "SOURCE_ACCESSION" to id,
                "SOURCE_DATABASE" to if (archived) "UniParc" else "UniProtKB",
                "SOURCE_URL" to response.uri().toString(),
            ),
        )
    }

    private fun request(path: String): HttpResponse<String> {
        fun send(version: HttpClient.Version) = http.send(
            HttpRequest.newBuilder(URI.create(baseUrl.trimEnd('/') + path)).version(version)
                .timeout(Duration.ofSeconds(20)).GET().build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        val preferred = http.version()
        return try {
            send(preferred)
        } catch (failure: IOException) {
            if (preferred != HttpClient.Version.HTTP_2 || failure is javax.net.ssl.SSLException) throw failure
            try {
                send(HttpClient.Version.HTTP_1_1)
            } catch (fallback: IOException) {
                fallback.addSuppressed(failure)
                throw fallback
            }
        }
    }
}
