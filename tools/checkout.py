"""Checks each sibling out at the commit set.json names, for a plain clone with no Workbench (standard library only).

    python tools/checkout.py [--root <folder that holds the siblings>] [project ...]

Each named project must already be cloned beside the Set, in a folder named after it (default: every line, passing
over one that is not cloned and has no public repository). The script fetches, checks the commit out detached, and
prints the order to build in: a project after the ones whose files it uses, as far as set.json says. A repository
published without its history does not hold the commit itself: there the script takes the commit of the line's branch
whose Source-Commit line names it, which has the same files. A build made this way is a development build: its bytes
are not checked against the set."""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent.parent


def git(folder: Path, *args: str) -> subprocess.CompletedProcess:
    return subprocess.run(["git", "-C", str(folder), *args], capture_output=True, text=True)


def published(folder: Path, branch: str, commit: str) -> str | None:
    """The commit the clone holds for a line: the line's own, else the one on origin's branch published from it."""
    if git(folder, "cat-file", "-e", f"{commit}^{{commit}}").returncode == 0:
        return commit
    shown = git(folder, "log", "--format=%H %(trailers:key=Source-Commit,valueonly,separator=%x20)",
                f"refs/remotes/origin/{branch}")
    for row in shown.stdout.splitlines():
        found, *sources = row.split()
        if commit in sources:
            return found
    return None


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=(__doc__ or "").splitlines()[0])
    parser.add_argument("--root", type=Path, default=HERE.parent, help="the folder that holds the siblings")
    parser.add_argument("projects", nargs="*")
    args = parser.parse_args(argv)
    lines = json.loads((HERE / "set.json").read_text(encoding="utf-8")).get("projects") or {}
    names = args.projects or sorted(lines)
    unknown = [n for n in names if n not in lines]
    if unknown:
        print(f"set.json has no line for {', '.join(unknown)}")
        return 2
    failed = False
    for name in names:
        folder = next((p for p in args.root.iterdir() if p.is_dir() and p.name.lower() == name.lower()), None)
        commit = lines[name]["commit"]
        if folder is None and not args.projects and not lines[name].get("url"):
            names = [n for n in names if n != name]  # no public clone to ask for
            continue
        if folder is None:
            where = lines[name].get("url") or "its repository"
            print(f"{name}: not cloned under {args.root}; clone {where} there first")
            failed = True
            continue
        git(folder, "fetch", "--quiet", "origin")
        found = published(folder, lines[name].get("branch") or "main", commit)
        if found is None:
            print(f"{name}: {folder} has neither {commit[:12]} nor a commit published from it")
            failed = True
            continue
        done = git(folder, "checkout", "--quiet", "--detach", found)
        if done.returncode:
            print(f"{name}: cannot check out {commit[:12]}: {done.stderr.strip()}")
            failed = True
        else:
            print(f"{name}: {folder} at {commit[:12]}" + ("" if found == commit else f", published as {found[:12]}"))
    print("build in this order: " + ", ".join(names))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
