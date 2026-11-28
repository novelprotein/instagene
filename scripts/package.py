import sys
from automation import gradle, main


def package_main():
    if len(sys.argv) < 2 or sys.argv[1].upper() not in {"DEB", "RPM", "MSI", "DMG", "APP_IMAGE"}:
        raise ValueError("Usage: python scripts/package.py {DEB|RPM|MSI|DMG|APP_IMAGE} [Gradle options]")
    gradle(":app-gui:jpackage", f"-PjpackageType={sys.argv[1].upper()}", "--info", "--stacktrace", *sys.argv[2:])


if __name__ == "__main__":
    main(package_main)
