package org.instagene.app.gui.tool.info

import java.net.URI

internal object ReferenceLinks {
    private val doiPattern = Regex("10[.][0-9]{4,9}/\\S+", RegexOption.IGNORE_CASE)
    private val bareDomain = Regex("^[^/\\s?#]+[.][^/\\s?#]+(?:[/?#].*)?$")
    private val pubMedId = Regex("[0-9]+")
    private val importedPubMedId = Regex("^([0-9]+)\\b")

    fun pubMed(value: String, imported: Boolean = false): String? {
        val trimmed = value.trim()
        val id = trimmed.replaceFirst(Regex("^PMID\\s*[:#]?\\s*", RegexOption.IGNORE_CASE), "")
        if (pubMedId.matches(id)) return id
        val url = webUri(trimmed)
        val host = url?.host?.lowercase()
        val path = url?.path.orEmpty().trim('/')
        val fromLink = when (host) {
            "pubmed.ncbi.nlm.nih.gov" -> path
            "ncbi.nlm.nih.gov", "www.ncbi.nlm.nih.gov" -> when {
                path.startsWith("pubmed/") -> path.removePrefix("pubmed/")
                path.startsWith("entrez/pubmed/") -> path.removePrefix("entrez/pubmed/")
                else -> ""
            }
            else -> ""
        }
        return fromLink.takeIf(pubMedId::matches)
            ?: if (imported) importedPubMedId.find(id)?.groupValues?.get(1) else null
    }

    fun link(value: String): URI? {
        val text = value.trim()
        pubMed(text)?.let { return URI.create("https://pubmed.ncbi.nlm.nih.gov/$it/") }
        val doi = text.replaceFirst(Regex("^DOI\\s*:\\s*", RegexOption.IGNORE_CASE), "")
        if (doiPattern.matches(doi)) return URI("https", "doi.org", "/$doi", null)
        val url = webUri(text) ?: return null
        if (url.host.lowercase() in setOf("doi.org", "dx.doi.org")) {
            if (!doiPattern.matches(url.path.removePrefix("/"))) return null
            return URI.create("https://doi.org${url.rawPath}")
        }
        return url
    }

    private fun webUri(text: String): URI? {
        val address = if (text.contains("://")) text else {
            if (!bareDomain.matches(text)) return null
            "https://$text"
        }
        return runCatching { URI(address) }.getOrNull()?.takeIf {
            it.scheme.lowercase() in setOf("http", "https") &&
                !it.host.isNullOrBlank() && it.userInfo == null && it.port in -1..65535
        }
    }
}
