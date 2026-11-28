from automation import ROOT, main, run, python_command, require
from html.parser import HTMLParser
from urllib.parse import unquote, urlsplit


class BrandingReferences(HTMLParser):
    def __init__(self):
        super().__init__()
        self.images = []
        self.icons = []
        self.canonical = ""

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if tag == "img" and urlsplit(attrs.get("src", "")).path.endswith("logo.png"):
            self.images.append(attrs["src"])
        if tag == "link" and "icon" in attrs.get("rel", "").split():
            self.icons.append(attrs.get("href", ""))
        if tag == "link" and attrs.get("rel") == "canonical":
            self.canonical = attrs.get("href", "")


def check_branding():
    source = (ROOT / "app-gui/src/native-package/icons/logo.png").read_bytes()
    site = ROOT / "site"
    require((site / "logo.png").read_bytes() == source, "Documentation logo differs from the canonical PNG")
    home = BrandingReferences()
    home.feed((site / "index.html").read_text(encoding="utf-8"))
    site_prefix = urlsplit(home.canonical).path
    for page in site.rglob("*.html"):
        parser = BrandingReferences()
        parser.feed(page.read_text(encoding="utf-8"))
        require(parser.images and parser.icons, f"Missing header logo or favicon in {page}")
        for reference in parser.images + parser.icons:
            url = urlsplit(reference)
            require(not url.scheme and not url.netloc, f"Expected a bundled branding image in {page}")
            # MkDocs uses site_url-prefixed absolute URLs on the 404 page.
            path = unquote(url.path)
            target = site / path.removeprefix(site_prefix).lstrip("/") if path.startswith("/") else page.parent / path
            require(target.is_file() and target.read_bytes() == source, f"Incorrect branding image {reference} in {page}")


def check_docs():
    python = python_command()
    result = run([python, "-c", "import mkdocs"], capture=True, check=False)
    require(result.returncode == 0, f'MkDocs is unavailable. Install: "{python}" -m pip install -r docs/requirements.txt')
    run([python, "-m", "mkdocs", "build", "--strict", "--site-dir", ROOT / "site"])
    require((ROOT / "site/index.html").is_file(), "Documentation build produced no index.html")
    check_branding()


if __name__ == "__main__":
    main(check_docs)
