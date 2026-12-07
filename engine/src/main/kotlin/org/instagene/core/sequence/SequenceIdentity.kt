package org.instagene.core.sequence
import java.io.File
import java.security.MessageDigest
import java.util.*

/** Stable, content-addressed identifiers compatible with the sequence identity workflow in ApE. */
object SequenceIdentity {
    const val SEGUID_KEY = "IG_SEGUID"

    data class SeguidV2(val variant: String, val digest: String) {
        override fun toString(): String = "$variant $digest"

        fun toStandardString(): String = "$variant=$digest"
    }

    /** Returns a SEGUID v2 checksum for the represented molecule, if its alphabet is supported. */
    fun seguidV2(seq: Seq): String? = seguidV2Value(seq)?.toStandardString()

    fun seguidV2Value(seq: Seq): SeguidV2? {
        val alphabet = when (seq.kind) {
            SeqKind.DNA -> "ACGTRYSWKMBDHVN"
            SeqKind.RNA -> "ACGURYSWKMBDHVN"
            SeqKind.PROTEIN -> "ACDEFGHIKLMNPQRSTVWYOUBJZX"
        }
        if (seq.bases.isEmpty() || seq.bases.any { it.uppercaseChar() !in alphabet }) return null
        val bases = seq.bases.uppercase()
        val double = seq.kind != SeqKind.PROTEIN && seq.molecule.strandedness == Strandedness.DOUBLE
        val prefix = (if (seq.isCircular) "c" else "l") + (if (double) "d" else "s") + "seguid"
        val digest = MessageDigest.getInstance("SHA-1")
        if (double) {
            val complement = Alphabet.reverseComplement(bases, seq.kind)
            val strands = if (seq.isCircular) {
                val forwardOffset = minimumRotation(bases)
                val reverseOffset = minimumRotation(complement)
                val forward = rotate(bases, forwardOffset)
                val reverse = rotate(complement, reverseOffset)
                if (forward <= reverse) forward to rotate(complement, -forwardOffset)
                else reverse to rotate(bases, -reverseOffset)
            } else bases to complement
            val (first, second) = strands
            digest.update(minOf(first, second).toByteArray(Charsets.US_ASCII))
            digest.update(';'.code.toByte())
            digest.update(maxOf(first, second).toByteArray(Charsets.US_ASCII))
        } else {
            val canonical = if (seq.isCircular) rotate(bases, minimumRotation(bases)) else bases
            digest.update(canonical.toByteArray(Charsets.US_ASCII))
        }
        return SeguidV2(prefix, Base64.getUrlEncoder().withoutPadding().encodeToString(digest.digest()))
    }

    /** Finds the lexicographically least rotation without enumerating rotations. */
    private fun minimumRotation(bases: String): Int {
        val size = bases.length.toLong()
        var first = 0L
        var second = 1L
        var matched = 0L
        while (first < size && second < size && matched < size) {
            val comparison = bases[((first + matched) % size).toInt()]
                .compareTo(bases[((second + matched) % size).toInt()])
            when {
                comparison == 0 -> {
                    matched++
                    continue
                }
                comparison > 0 -> first = maxOf(first + matched + 1, second + 1)
                else -> second = maxOf(second + matched + 1, first + 1)
            }
            matched = 0
        }
        return minOf(first, second).toInt()
    }

    private fun rotate(bases: String, offset: Int): String {
        val start = Math.floorMod(offset, bases.length)
        return if (start == 0) bases else bases.substring(start) + bases.substring(0, start)
    }

    /** Returns a lowercase SHA-256 digest of the biological sequence and alphabet. */
    fun sha256(seq: Seq): String = digest("${seq.kind.name}\n${seq.bases.uppercase()}")

    /** Identity of a parsed record independent of its source path and position in a file. */
    fun recordFingerprint(seq: Seq): String = digest(
        kotlinx.serialization.json.Json.encodeToString(
            seq.copy(metadata = seq.metadata.filterKeys { it != "SOURCE_FILE" && it != "SOURCE_SHA256" }.toSortedMap()),
        )
    )

    /** Returns the compact cdseguid-like identifier used in exported records. */
    fun cdseguid(seq: Seq): String = "cdseguid-" + sha256(seq).take(20)

    fun verify(seq: Seq): Boolean = seq.uniqueIdentifier?.let { it == cdseguid(seq) } ?: false

    /** SHA-256 of the source bytes, used to make imported records traceable. */
    fun sourceSha256(file: File): String {
        val checksum = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                checksum.update(buffer, 0, count)
            }
        }
        return checksum.digest().joinToString("") { "%02x".format(it) }
    }

    /** Adds source-file provenance without changing the biological sequence. */
    fun withSourceFile(seq: Seq, file: File): Seq = withSourceFile(seq, file, sourceSha256(file))

    fun withSourceFile(seq: Seq, file: File, checksum: String): Seq = seq.copy(
        metadata = seq.metadata + mapOf(
            "SOURCE_FILE" to file.absoluteFile.normalize().path,
            "SOURCE_SHA256" to checksum,
        ),
    )

    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

}
