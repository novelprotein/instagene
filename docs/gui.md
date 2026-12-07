# Desktop GUI guide

The desktop application is InstaGene's main researcher-facing workspace. It
combines document tabs, a project browser, sequence editing, annotation tools,
maps, restriction analysis, primer design, and analysis workflows in one
application.

## Launching

Use a native installer when possible. Native Windows, macOS, and Linux packages
bundle their Java runtime. The portable JAR requires Java 21 or newer.

Most users launch the installed application from the Windows Start menu, macOS
Applications folder, or Linux application menu. You can also launch it from a
terminal:

~~~bash
python scripts/run.py gui
java -Xmx8g -jar instagene-gui.jar
instagene gui plasmid.gb
~~~

The optional file argument opens when the application starts. You can also
open files later from the welcome screen, the File menu, or drag-and-drop.

## Interface font

Open **File → Preferences → General** to choose an **Interface font** and
**Font size**. The preview shows the selected font before you apply it.
Click **OK** to update the interface and remember the choice for future launches;
**Cancel** leaves your current settings unchanged. Choose **Theme default** to
follow the selected theme again. The interface font family applies to menus and
controls; the sequence editor keeps a monospaced grid so every column stays
aligned, and follows your chosen font size, updating its base spacing
immediately. With theme defaults selected, sequence text uses a 14-point
monospaced font. **View → Reset Zoom** restores the saved font size. Map labels
retain their specialized font controls.

## First-use workflow

1. Open a sequence or project from the welcome screen.
2. Confirm the record identity and molecule properties on **Info**.
3. Use **Map** for a circular overview or **Sequence** for base-level work.
4. Review or create annotations in **Features**.
5. Check restriction sites in **Analysis → Design & Clone → Restriction Digest** before choosing an assembly strategy.
6. Design primers in **Analysis → Design & Clone → Primers**, then save them to **Library** if they should
   be reused.
7. Use **Analysis** for higher-level calculations and workflows.
8. Use **History** to review edits and recorded project operations.

The tool tabs are shared across document tabs. Changing the active document
binds the panels to that document; it does not create a separate tool panel
for every open file.

## Workspace tabs

### Info

![Info tab showing molecule properties and statistics](screenshots/info.png)

The Info tab is the quickest sanity check after opening a file. Review the
name, compact description, molecule type, topology, strand orientation,
methylation, end chemistry, record/file dates, and stable CD-SEGUID. The
record metadata section stores author, sequence class, lab host type and strain,
natural/synthetic classification, record comments, and references. Sequence
class choices are grouped into biological source, sequence content, and archive
or submission class. Select one explicit primary class; the field remains
editable for classifications not present in the catalog, and InstaGene does
not infer a class from a sequence, organism name, accession, or example.
Every catalog choice has a UI label followed by a three-letter sequence-class
code, such as `Plant (PLT)`. Documented NCBI
codes are used where applicable; other codes are explicitly InstaGene-defined
and are not presented as NCBI divisions. The user-facing labels can be more
granular than an official database division. For example,
Plant, Fungal, and Algal are separate application choices even though NCBI
groups those source records under PLN; the UI does not pretend that each has a
separate PLN division code.
Imported record comments and citations are kept as source fields; application
provenance is stored separately under namespaced `IG_*` metadata.
Scientific references can retain PubMed/NCBI identifiers or source links;
**Resolve NCBI** fills in citation details without discarding the raw link.
Statistics appear before References so the most useful sequence summary is
visible first. Reference actions are grouped by editing, linking, and lookup; **Select in Features** selects every
feature linked by a citation qualifier or
cited coordinate range, while **Reveal in Sequence** opens the first linked
feature.
Original author and reference fields are preserved for bundled source records;
new or imported records are not assigned an author without provenance. Unknown
Dam, Dcm, or CpG state is shown explicitly and leaves potential
restriction sites visible with an uncertainty note. The right column also
shows base composition, GC/Tm/molecular weight, skews, ambiguity, homopolymer,
complexity, entropy, diversity, di-/trinucleotide counts, and annotation counts.
Use **Copy** beside CD-SEGUID to copy the current identity; metadata edits are
committed automatically when their fields lose focus or when the document is
saved.

Archive/submission choices include EST, PAT, STS, GSS, HTG, HTC, ENV, WGS,
TSA, TLS, TPA, and CON. `Contig or assembly record (CON)` describes an
assembly record and may contain assembly information without sequence bases;
it is not a biological-source classification. See the [NCBI GenBank division
and high-throughput sequence documentation](https://www.ncbi.nlm.nih.gov/genbank/htgs/divisions/)
for the source terminology.

### Map

![Map tab showing a circular annotated plasmid](screenshots/map.png)

Map displays circular or linear sequence features overlay in sections over the sequence.
The map follows the sequence topology; change topology in the sequence properties,
not in the map. For circular plasmids, use the controls to show feature labels, choose whether
all or only visible annotations receive labels, and show restriction sites.
Labels fall back from the feature name to `label`, `gene`, and feature type
qualifiers when a name is not present. Select a feature or map region and the
same region will be selected in the sequence and feature tools. The map can be
exported as PNG or SVG for reports and records.
Use the `−` and `+` controls to zoom from 50% to 600%; the percentage shown
between them is a read-only indicator, and **Reset** returns to 100%. Enlarged
circular and linear maps remain navigable through the scrollbars. Feature
labels reflow with the zoomed map, adjust as the viewport scrolls, and fade at
viewport edges to keep callouts attached and readable without changing sequence
coordinates or export dimensions.

### Sequence

Use the single **Split View** toggle beside the Arrangement selector in the
split-workspace header, or the checkable **View → Split View** command, to work
with the map and sequence together. Split View is a workspace toggle rather
than a separate tab. Choose **Side by side** or **Stacked** and drag the divider
to allocate space. Sequence selections can be cited directly from the context
menu, either with an existing reference or a newly entered one.
Use **Rotation** on a circular map to rotate its on-screen view while keeping
the sequence origin and coordinates.

![Sequence tab showing colored bases and feature tracks](screenshots/seq.png)

Sequence is the direct nucleic base editor. It displays nucleotide or protein text with
features highlighted and researcher-facing coordinates. Type valid residues to
insert them at the caret or replace the current selection; Backspace/Delete,
clipboard operations, and all resulting annotation shifts are undoable. Feature
segments and primer bindings are clipped or shifted with edits. Use the Edit
menu for reversible changes, keyboard selection, clipboard operations, and zoom
controls. Save before closing if the edit should be retained.

### Enzyme

**Analysis → Design & Clone → Restriction Digest** lists the enabled restriction-enzyme catalog and the cut count
for the active sequence. Select an enzyme to inspect individual sites, check
enzymes for a working digest, and review the resulting fragments. The panel
also supports custom enzyme definitions and catalog preferences. Large-sequence
cut counts arrive asynchronously; completed enzyme rows surface as the catalog
scan progresses, with a completed-enzyme counter and **Cancel scan** control,
so the editor remains usable while a scan is running.

### Analysis

![Analysis tab showing assembly workflow controls](screenshots/analysis.png)

Analysis groups workflows by task rather than by file format. Depending on the
selected workflow, you can explore search and find, sequence statistics, graph
profiles, ORFs, alignments, Sanger reads, NCBI/BLAST queries, virtual gels,
assembly, recombination, CRISPR guides, site domestication, and calculators.
Read the inputs and warnings shown by each workflow before treating a result as
an experimental decision.

The Sanger Alignment workflow accepts multiple ABI/AB1 or SCF files, and can
also scan a selected folder recursively. Set the minimum quality threshold,
align the reads, then select a result row to inspect mismatch coordinates,
nearby called bases/quality values, and raw A/C/G/T signal traces when the file
contains them. The report distinguishes substitutions, low-quality calls,
insertions, deletions, and uncovered reference bases. Unreadable files are
summarized without discarding valid reads; export the completed verification as
Markdown or JSON.

Use **Chromatogram** to inspect the signal and base calls of a single trace.
Use **Center on call** to move through the signal plot. **Print trace**
prints the current plot, including to an operating-system PDF printer. **Correct call** overlays a substitution. Undo it
with **Undo correction**,
or save and reopen the correction file alongside the original trace.
Use **Sanger Alignment** to verify reads against a reference document.
Use **Sanger Contigs** to assemble local trace or FASTA reads with optional
CAP3 on your PATH and open a contig as a separate document.
Use **Alignment** for pairwise and multiple sequence alignments and to export
FASTA, Clustal, Stockholm, PHYLIP, SVG, or PNG. For an optional external
aligner, configure its executable in Preferences or select the built-in
algorithm.

The **NCBI / BLAST** workspace makes remote actions explicit. Its **Result
cache** control starts at **Network only** and does not write responses until a
researcher selects a cache mode. The other choices reuse a local,
integrity-checked NCBI cache, prefer a fresh response with an offline fallback,
or work cache-only. When a GenBank record is opened, its Info metadata records
the request, response SHA-256, retrieval time, and whether the result came from
the network or cache. BLAST jobs remain live, remote requests and are not
silently replayed from a response cache.

In **Gel**, use **Save gel** to keep the completed lane and band layout with
its simulation settings. **Open gel** restores the result and settings.
Add a lane from the current document, move or remove selected lanes, and
apply changed gel settings to the layout before saving.

Use **UniProt** to import a protein by accession. The workspace tries
UniProtKB first and checks UniParc when the accession is missing. The
imported protein retains the source database and accession.

### Features

![Features tab showing annotated regions](screenshots/features.png)

Features is the annotation table. It shows name, type, start, end, strand,
length, and description. Add a feature from a selection, create one manually,
edit its qualifiers, display properties, delete it, or save it to the feature
library.

#### Annotating a record

1. Select bases in **Sequence** and choose **Tools → Features → Add Feature
   from Selection**, or use **Add Feature Manually** when coordinates are
   already known.
2. Set a clear name, a suitable feature type, the strand, and notes or
   qualifiers needed by the next tool in the workflow. Coordinates shown in the
   editor are one-based and inclusive.
3. Use **Edit Element** to change color, visibility, display order, translation
   settings, and annotations. Save recurring annotations to the Feature Library
   for reuse.
4. **Auto-annotate** scans using bundled presets and saved definitions. Search
   both strands when appropriate, then review each match before saving. Its
   preview reports definitions completed and can be cancelled; applying a large
   library also continues in the background.

Use GenBank for annotated, circular, or metadata-rich records. FASTA cannot
retain features, qualifiers, colors, circular topology, record metadata, or
molecule chemistry; GFF3 is annotation-centric and should be checked against
its associated sequence. The same short guide is available in **Help → Feature
annotation guide**.

### Primers

![Primers workspace showing an amplicon and designed primer pair](screenshots/primers.png)

Primers designs candidates for a selected or explicitly entered amplicon. Set
the target melting temperature, inspect length, Tm, GC content, and sequence,
then copy the pair as FASTA or save it to the Library. Candidate screening is a
design aid; check primer specificity, synthesis constraints, and the intended
reaction conditions separately.

### Library

![Library tab showing saved features and primers](screenshots/library.png)

Library stores reusable primers, fragments, and features. Select an item to
copy it, edit it, delete it, open it as a sequence, or jump to its source
annotation when a source record is available. The library is user preference-backed,
so keep project-specific records and reusable lab assets organized intentionally.

Open **Primer Catalog** in Library to label saved primers, find entries by
label, name, or sequence, and transfer primers between installations. CSV
and TSV import accept headers with `name` and `sequence` columns. You can
also import supported primer annotations from a SnapGene `.dna` file. The
preview lets you select valid rows and identifies invalid and duplicate rows. A catalog export
also preserves labels, descriptions, molecule kind, and source context.
Import adds distinct primers to the current library.
Choose the InstaGene JSON format to exchange the catalog between
installations. Use **Filter by label** to find primers with an exact label.

### History

![History tab showing recorded document and project changes](screenshots/history.png)

History records opened and closed documents, project operations, edits, and
important molecule changes. Use it to understand how a record reached its
current state and to support reproducibility. History is an audit aid, not a
replacement for version control or a laboratory notebook.

Use **Checkpoints** to browse restorable edits and open one as a new document. **Export history** saves available
checkpoints and their chronological
relationships. A generic ELN/LIMS ZIP also includes available checkpoints for
the active project file. Use **Open history** to browse a shared JSON or ZIP.
For a new ZIP handoff, **Open shared sequence** loads the included sequence
into its own tab while the checkpoint browser stays open. Select a
checkpoint in the history tree to see its parent and snapshot details. **Print history**
prints the filtered history table.

## Menus and common actions

### File

- **Open** and **Open Project** load sequence files or project folders.
- **Recent Files** and **Recent Projects** reopen previously used locations.
- **Save** and **Save As** write the active record.
- **Close Tab** closes one document after the normal unsaved-change check.
- **Exit** closes the window, persists project state, cleans up workers, and
  asks about unsaved documents before the application exits.

### Edit and View

Edit provides undo, redo, clipboard operations, selection, and sequence edits.
View provides zoom, panel navigation, the file browser, and theme controls.
Use **Print Sequence View** to print the current sequence visualization.
The platform menu shortcut is Ctrl on Windows/Linux and Command on macOS.

### Project

Projects keep a folder of sequence and supporting files together. The project
browser can open files in tabs, search project content, manage collections, and
run supported batch operations. Project search groups matches and lets you
filter by result type, file type, and topology. Searches include sequence
annotations, project history, alignment rows, and gel lanes or band sizes.
Double-click a result to open its record and reveal the
match. **Project → Map Overview** displays several maps from selected files and
opens the chosen record. Project manifests and edit history travel with the
project folder. **Reload Project from Disk** refreshes clean tabs, preserves
dirty buffers as local conflicts, keeps tabs whose source is unavailable, and
can open newly declared manifest files. Detached records retain their
selection when the original record can be identified after reordering.
When the saved record is unavailable or ambiguous, reopen the source to select it.

With a sequence tab active, **Project → ELN / Lab Notebook** copies a Markdown
summary or exports individual sequence, primer CSV, map SVG, and report
attachments. **Export Generic ELN/LIMS Bundle** writes a local vendor-neutral
ZIP containing a versioned integrity manifest, standard sequence attachments,
primer CSV, provenance summary, and a map SVG when the sequence is non-empty.
It never uploads data or contacts a vendor. See the
[researcher handoff guide](tasks.md#hand-off-a-record-to-an-eln-or-lims).

### Tools and Actions

Tools exposes restriction-enzyme management, primer actions, library actions,
analysis workflows, and optional external tools. Actions provides shortcuts to
the analysis workflows most often used from the active sequence.

## Saving and format choice

Use GenBank when the record has annotations, primers, circular topology,
provenance, or molecule properties that should survive a round trip. Use FASTA
for a simple sequence or when a downstream tool specifically requires it. GFF3
is useful for annotation-centric exchange, but it should be checked against the
associated sequence before use.

## Responsiveness and large files

File parsing and large digest/feature-library scans are designed to run away
from the Swing event thread. Some workflows continue in the background and
apply results only when they still match the active document. The practical
workload targets are a 10 kb plasmid opening and rendering within roughly two
seconds on a typical desktop, a 100 kb construct with responsive scrolling,
and multi-megabase files with visible background work and cancellation where a
workflow supports it. Sequence rendering paints only rows in the viewport;
tables use Swing's viewport rendering rather than creating cells for every
record. Loading a very large genome can still require substantial memory and
time, so use a machine with enough RAM and avoid opening multiple copies
unnecessarily.

## Troubleshooting

| Symptom | What to check |
|---|---|
| File does not open as a sequence | Check the extension and first lines; unknown or proprietary formats may need a converter. |
| Features disappear after export | Prefer GenBank; FASTA does not carry the full feature table. |
| A digest table is temporarily empty | Wait for the asynchronous scan, or check that the active document is a nucleotide sequence. |
| A project opens without expected files | Keep the project manifest and files together; inspect the project browser paths. |
| The app does not start | Try the native package, verify the portable JAR uses Java 21+, and check that the OS has a display session. |
