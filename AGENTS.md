# InstaGene Project Instructions

## Build, Test & Run

Always use the scripts in the `./scripts` directory for all build, test, and run operations:

- **Compile**: Use `python scripts/compile.py` with an optional target (`engine`, `cli`, `gui`, `web`, or `all` which is the default). Example: `python scripts/compile.py engine`
- **Test**: Use `python scripts/test.py` with an optional target (`engine`, `cli`, `gui`, `web`, or `all` which is the default). Example: `python scripts/test.py all`
- **Run**: Use `python scripts/run.py` with an optional target (`cli`, `gui`, or `web`; default `gui`).

Do **not** invoke `gradlew` or `gradlew.bat` directly. Always go through the Python scripts.
