"""Check the branch and commit subjects for a pull request."""

import argparse
import re
import subprocess
import sys


TYPES = "feat|fix|docs|refactor|perf|test|build|ci|chore|style|revert"
BRANCH = re.compile(rf"(?:{TYPES})/[a-z0-9]+(?:-[a-z0-9]+)*")
SUBJECT = re.compile(rf"(?:{TYPES})(?:\([a-z0-9][a-z0-9._/-]*\))?!?: \S.*")


def git(*args):
    return subprocess.check_output(["git", *args], encoding="utf-8", errors="replace")


def violations(branch, base, head, pr_title=None):
    if not BRANCH.fullmatch(branch):
        yield f"Branch {branch!r} must use <type>/<kebab-case>, e.g. fix/dictionary-download."
    if pr_title is not None and not SUBJECT.fullmatch(pr_title):
        yield f"PR title {pr_title!r} must use Conventional Commits, e.g. feat(reader): add bookmarks."

    base_sha = git("rev-parse", "--verify", "--end-of-options", f"{base}^{{commit}}").strip()
    head_sha = git("rev-parse", "--verify", "--end-of-options", f"{head}^{{commit}}").strip()
    log = git("log", "--encoding=UTF-8", "--no-merges", "--format=%h%x00%s", "-z", f"{base_sha}..{head_sha}", "--")
    if log:
        fields = log.removesuffix("\0").split("\0")
        for sha, subject in zip(fields[::2], fields[1::2], strict=True):
            if not SUBJECT.fullmatch(subject):
                yield f"Commit {sha} {subject!r} must use Conventional Commits, e.g. fix: preserve reading progress."


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", required=True)
    parser.add_argument("--head", default="HEAD")
    parser.add_argument("--branch", help="defaults to the current local branch")
    parser.add_argument("--pr-title")
    args = parser.parse_args()

    branch = args.branch if args.branch is not None else git("branch", "--show-current").strip()
    errors = list(violations(branch, args.base, args.head, args.pr_title))
    for error in errors:
        print(error, file=sys.stderr)
    if errors:
        print("See CONTRIBUTING.md for the Git conventions.", file=sys.stderr)
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
