"""Expose the canonical application logo to MkDocs without duplicating source artwork."""
from pathlib import Path
from mkdocs.structure.files import File


def on_files(files, config):
    icons = Path(__file__).resolve().parent.parent / "app-gui/src/native-package/icons"
    files.append(File("logo.png", src_dir=str(icons), dest_dir=config.site_dir,
                      use_directory_urls=config.use_directory_urls))
    return files
