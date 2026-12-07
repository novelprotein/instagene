# Desktop parity with SnapGene 9.0.1

The comparison uses the [SnapGene Viewer](https://www.snapgene.com/snapgene-viewer),
[feature list](https://www.snapgene.com/features), and
[9.0 release notes](https://www.snapgene.com/updates/snapgene-version-9-0-0)
and [9.0.1 patch notes](https://www.snapgene.com/updates/snapgene-version-9-0-1).
**Verified** means that InstaGene has automated coverage for the specific
workflow listed. **Partial** means that the scope or verification differs.
**Missing** means that no equivalent workflow is currently available.

| Workflow | Status | Evidence or limit |
| --- | --- | --- |
| Multi-record FASTA and GenBank opening and conversion | Partial | Tests cover source-byte preservation, destination collisions, and fingerprint-based restoration after reordering. Convert Selected previews separate GenBank destinations. |
| Direct SnapGene DNA import | Partial | Read-only import preserves supported features, primer annotations, and descriptive notes. Unsupported packets and fields are reported. The synthetic packet test and optional independent fixture check cover circular annotations. |
| Map and sequence split view | Partial | GUI tests cover both orientations and reuse of the existing map and editor. Interactive resizing still needs cross-platform smoke checks. |
| Circular map display rotation | Partial | GUI tests cover rotated input coordinates and per-document state. |
| Multifile map overview | Partial | The desktop overview displays up to six maps at once and opens the selected record. |
| Project search | Partial | Filters cover result type, file type, and topology. Search covers overlapping sequence hits, qualifiers, history, alignment rows, and saved gel lanes and band sizes. SnapGene offers additional structured query filters. |
| Reusable primer catalog | Partial | CSV, TSV, and supported primers from `.dna` files use a review step. JSON preserves the full catalog. SnapGene database interchange is missing. |
| Restorable edit checkpoints | Partial | Standalone version 1 histories remain readable. A verified ELN/LIMS ZIP includes the current sequence and available linked snapshots for the active project record. The checkpoint tree shows parent links and opens ancestors in new tabs. SnapGene document-embedded history uses a separate format. |
| Editable gel layouts | Verified | Tests cover lane addition, reordering, removal, and JSON round trips for band results and gel settings. |
| Trace inspection, reference verification, and alignment | Partial | The standalone viewer draws AB1/SCF channels and can print the current signal plot. Trace corrections are undoable and stored in a trace-bound sidecar. Reference verification and alignment exports remain separate workflows. |
| De novo Sanger contigs | Partial | The workspace loads results from optional CAP3. An executable fixture verifies output handling. Verification with an installed CAP3 distribution is pending. |
| UniProt accession import | Verified | Mocked tests cover UniProtKB, UniParc fallback, and source provenance. The opt-in live UniProtKB check passed on Windows with HTTP/1.1 fallback available. |
| Vendor-managed integrations | Missing | The generic local ELN/LIMS bundle provides an exchange route. |

On November 29, 2026, Windows startup and exit passed. The full automated run
passed 30 Python and 773 JVM tests, with four JVM skips. It included the
independent circular SnapGene fixture and a live UniProtKB import. Linear
and malformed input checks used generated packet fixtures. A broader set of
SnapGene 9-generated files, interactive layout and PDF checks, and installed
CAP3 verification are still pending.

Set `INSTAGENE_CHECK_UNIPROT=1` to include the live accession check in the
engine tests. Set `INSTAGENE_CAP3_TEST_EXECUTABLE` to an installed CAP3 path
to exercise that executable using synthetic reads. The independent SnapGene
check accepts the [Biopython looped-feature fixture](https://github.com/biopython/biopython/blob/master/Tests/SnapGene/looped_feature.dna)
through `INSTAGENE_SNAPGENE_TEST_FIXTURE` and checks its SHA-256 before and
after import.
