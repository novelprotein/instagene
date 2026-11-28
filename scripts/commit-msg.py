from pathlib import Path
import re
import sys
from automation import main, require


def validate(subject):
    if subject.startswith(("Merge ", "Revert ", "fixup! ", "squash! ")):
        return
    require(bool(subject.strip()), "Commit blocked: empty commit message.")
    require(len(subject) >= 8, "Commit blocked: subject too short. Describe the change in a few words.")
    require(not re.fullmatch(r"wip|fix|done|stuff|update|misc|tweaks?", subject, re.I),
            "Commit blocked: placeholder subject. Use a descriptive summary.")


if __name__ == "__main__":
    main(lambda: validate(Path(sys.argv[1]).read_text(encoding="utf-8").split("\n")[0]))
