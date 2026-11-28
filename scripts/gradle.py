"""Run arbitrary Gradle tasks through the repository's script layer."""
import sys
from automation import gradle, main

if __name__ == "__main__":
    main(lambda: gradle(*sys.argv[1:]))
