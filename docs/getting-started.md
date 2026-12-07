# Getting Started

This page explains how to install InstaGene, launch it, and open your first
sequence. For a tour of the workspaces, see the [GUI Reference](gui.md).

## Choose an installation method

### Windows

Download the `.msi` from a tagged GitHub Release or from the CI artifacts for
the commit you want to try. Run the installer and launch **InstaGene** from the
Start menu or desktop shortcut. The installer includes a Java runtime, so a
separate Java installation is not required.

The MSI registers the supported sequence and alignment extensions for the
installed user. Chromatogram files are opened through the Sanger and
chromatogram tools. If Windows has another default application for a format, use
**Open with → InstaGene** or drag the file from Explorer into the window.

### macOS

Download the `.dmg`, open it, and drag `InstaGene.app` to Applications. Launch
it from Finder, then use **File → Open** or drag files from Finder into the
window. macOS may show its normal warning for an application downloaded from
the internet; use the system’s documented **Open** action if you trust the
release source.

### Linux

For Debian or Ubuntu, install the `.deb`:

~~~bash
sudo apt install ./instagene_0.0.4_amd64.deb
instagene plasmid.gb
~~~

For Fedora/RHEL, use the `.rpm`. The app-image archive is a portable option
when you do not want a system package. Extract it, make the launcher executable
if necessary, and run the included application.

### Portable GUI JAR

The portable JAR works on desktop operating systems with Java 21 or newer:

~~~bash
java -Xmx8g -jar instagene-gui.jar
~~~

The `-Xmx` value is the maximum heap available to the application. Increase it
for very large genomes only when the machine has enough memory.

## Build from source

The repository includes the Gradle wrapper. JDK 21 and Python 3.12 or newer are
required to build from source:

~~~bash
git clone https://github.com/novelprotein/instagene.git
cd instagene
python scripts/check-build.py
~~~

Run one front end directly:

~~~bash
python scripts/run.py gui
python scripts/run.py cli --args="help"
python scripts/run.py web --args="--port 8080"
~~~

Use the same Python commands on Windows, macOS, and Linux.

## Open your first sequence

![InstaGene welcome screen with file, project, and new-document actions](screenshots/welcome.png)

The welcome screen provides the starting actions for the desktop application.
Open a sequence file, open an existing project, create a new document, or
choose an available recent file or project.
Bundled examples are complete offline NCBI source records; see
[bundled example provenance](examples.md) for the original accession and
reference fields behind each record. Alignment and chromatogram workflows use
files supplied by the researcher.

1. Start InstaGene.
2. Choose **Open File...** on the welcome screen, or use **File → Open**.
3. Select a FASTA or GenBank file.
4. Begin on **Info** to check the molecule type, topology, length, and
   composition.
5. Use **Sequence** to inspect or edit bases, **Features** for annotations,
   and **Map** for a circular plasmid view.
6. Save with **File → Save**. For annotated or circular records, GenBank is
   generally the safest export format because FASTA does not retain the full
   feature table.

## Supported files

| Family | Common extensions | Built-in behavior |
|---|---|---|
| FASTA and bare sequence | `.fa`, `.fasta`, `.fna`, `.fas`, `.faa`, `.seq`, `.txt` | Read and write sequence records |
| GenBank / ApE | `.gb`, `.gbk`, `.genbank`, `.ape` | Read and write annotations and topology |
| GFF3 | `.gff`, `.gff3` | Read and write annotations with sequence data |
| EMBL / ENA | `.embl`, `.ena` | Read and write flat-file sequence records |
| Swiss-Prot | `.swiss`, `.sprot`, `.dat` | Read and write protein-style flat-file records |
| FASTA alignment | `.afa`, `.msa` | Read and write multi-record FASTA alignment input |
| Clustal alignment | `.aln`, `.clustal` | Read and write Clustal alignment input |
| Stockholm alignment | `.sto`, `.stockholm` | Read and write Stockholm alignment input |
| PHYLIP alignment | `.phy`, `.phylip`, `.ph` | Read and write sequential PHYLIP alignment input |
| Chromatograms | `.ab1`, `.abi`, `.scf` | Read sequencing trace calls where supported |
| Notes and documents | `.md`, `.markdown`, `.notes`, `.log`, images, PDF | Edit text in-app or open with the operating system |

For a proprietary or legacy sequence file, configure an external converter if
one is available. A converter must emit FASTA, GenBank, EMBL, or GFF3; it is
not included with the application. The desktop app can import SnapGene
`.dna` files with a limited, read-only reader. Review the import notices
or use SnapGene's GenBank export if you need a migration fallback.

The [format matrix](formats.md) lists the exact built-in, converter-backed, and
deferred families. The [migration guide](migration.md) gives a safe review
sequence for moving work from another application or ELN.

## Build and packaging tasks

| Command | Purpose |
|---|---|
| `python scripts/check-build.py` | Build all modules and run checks and tests |
| `python scripts/run.py gui` | Run the desktop application |
| `python scripts/run.py cli --args="help"` | Show CLI commands |
| `python scripts/run.py web --args="--port 8080"` | Start the local web front end |
| `python scripts/gradle.py :app-cli:bench` | Run engine benchmarks |
| `python scripts/gradle.py :app-gui:jpackage -PjpackageType=DEB` | Build a Linux DEB |
| `python scripts/gradle.py :app-gui:jpackage -PjpackageType=RPM` | Build a Linux RPM |
| `python scripts/gradle.py :app-gui:jpackage -PjpackageType=MSI` | Build a Windows MSI |
| `python scripts/gradle.py :app-gui:jpackage -PjpackageType=DMG` | Build a macOS DMG |

Native installers must be built on their target operating system because
`jpackage` does not cross-compile desktop packages.

### File associations

Installed Windows, macOS, and Linux packages register InstaGene as an available
handler for FASTA (`.fa`, `.fasta`, `.fna`, `.fas`, `.seq`), GenBank (`.gb`,
`.gbk`, `.genbank`, `.ape`), GFF3 (`.gff`, `.gff3`), EMBL/ENA (`.embl`, `.ena`),
Swiss-Prot (`.swiss`, `.sprot`, `.dat`), and FASTA alignment (`.aln`, `.afa`,
`.msa`), Clustal (`.clustal`), Stockholm (`.sto`, `.stockholm`), and PHYLIP
(`.phy`, `.phylip`, `.ph`) files. The installer does not force a new default
application; choose InstaGene from the operating system's **Open With** or
**Default Apps** UI when needed.

Portable JAR and app-image downloads do not modify operating-system file
associations. Open files from InstaGene, drag them onto the window, or create a
manual association to the portable launcher if that is preferred. ABI/AB1 and
SCF chromatograms are not registered yet because their direct in-app analysis
workflow is still separate from the general sequence opener.
