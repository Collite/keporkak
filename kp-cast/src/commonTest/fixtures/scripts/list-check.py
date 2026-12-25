#!/usr/bin/env python3
"""The fixture cast's check command (KT-a S1.3 T7): it stands where the fixture type stage-list's `check.command` names it,
`scripts/list-check.py` under the checkout that holds the cast — here, the fixtures folder. Called as flag 1 of S1.3 says:
`list-check.py --project <project folder> <file>`. A list passes when it has the headings `## Scope fence` and `## Tasks`.
Exit: 0 it passes · 1 it does not · 2 the call is not flag 1's, or the file cannot be read. Its last line says which."""
import os
import sys


def main(argv):
    if len(argv) != 3 or argv[0] != "--project" or not os.path.isabs(argv[1]) or not os.path.isabs(argv[2]):
        print(f"list-check (fixture): the call is not --project <folder> <file>, both absolute: {argv}")
        return 2
    if os.path.realpath(os.getcwd()) != os.path.dirname(os.path.dirname(os.path.realpath(__file__))):
        print(f"list-check (fixture): run in {os.getcwd()}, not in the checkout that holds the cast")
        return 2
    try:
        with open(argv[2], encoding="utf-8") as listed:
            lines = listed.read().split("\n")
    except OSError as error:
        print(f"list-check (fixture): {argv[2]} cannot be read: {error.strerror}")
        return 2
    missing = [heading for heading in ("## Scope fence", "## Tasks") if heading not in lines]
    if missing:
        print(f"list-check (fixture): {os.path.basename(argv[2])} fails — no {', '.join(missing)}")
        return 1
    print(f"list-check (fixture): {os.path.basename(argv[2])} passes")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
