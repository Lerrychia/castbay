#!/usr/bin/env python3
"""Apply the repository's local compatibility patches to the pinned UxPlay submodule."""

from pathlib import Path
import subprocess
import sys


ROOT = Path(__file__).resolve().parent.parent
UXPLAY = ROOT / "third_party" / "UxPlay"
PATCH = ROOT / "airplay" / "patches" / "uxplay-high-fd-poll.patch"


def git_apply(*args: str) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        ["git", "-C", str(UXPLAY), "apply", "--unidiff-zero", *args, str(PATCH)],
        text=True,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        check=False,
    )


def main() -> int:
    if not (UXPLAY / ".git").exists() and not (ROOT / ".gitmodules").exists():
        print(f"UxPlay submodule is missing: {UXPLAY}", file=sys.stderr)
        return 1
    if not (UXPLAY / "lib" / "raop_rtp.c").is_file():
        print("UxPlay submodule is not initialized; initialize third_party/UxPlay first.", file=sys.stderr)
        return 1
    if not PATCH.is_file():
        print(f"UxPlay patch is missing: {PATCH}", file=sys.stderr)
        return 1

    already_applied = git_apply("--reverse", "--check")
    if already_applied.returncode == 0:
        print("UxPlay compatibility patches are already applied.")
        return 0

    check = git_apply("--check")
    if check.returncode != 0:
        print("Could not apply UxPlay compatibility patch:", file=sys.stderr)
        print(check.stderr.strip(), file=sys.stderr)
        return check.returncode or 1

    applied = git_apply()
    if applied.returncode != 0:
        print("Failed to apply UxPlay compatibility patch:", file=sys.stderr)
        print(applied.stderr.strip(), file=sys.stderr)
        return applied.returncode or 1

    print("Applied UxPlay high-file-descriptor compatibility patch.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
