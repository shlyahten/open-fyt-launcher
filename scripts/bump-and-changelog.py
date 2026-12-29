#!/usr/bin/env python3
"""
Computes the next semantic version (Conventional Commits) and versionCode + 1,
updates app/build.gradle.kts and app/src/main/assets/changelog.txt,
and writes release metadata to release-notes.md and GITHUB_OUTPUT.
"""

from __future__ import annotations

import os
import re
import subprocess
import sys
from pathlib import Path

GRADLE_FILE = Path("app/build.gradle.kts")
CHANGELOG_ASSET = Path("app/src/main/assets/changelog.txt")
NOTES_FILE = Path("build/release-notes.md")

CONV_RE = re.compile(r"^(?P<type>[a-zA-Z]+)(?:\([^)]+\))?(?P<bang>!)?:\s*(?P<desc>.+)$")


def run_git(*args: str) -> str:
    result = subprocess.run(["git", *args], capture_output=True, text=True, check=False)
    return result.stdout.strip()


def parse_version(text: str) -> tuple[int, int, int]:
    parts = text.lstrip("v").split(".")
    if len(parts) != 3:
        raise ValueError(f"Expected X.Y.Z version, got: {text!r}")
    return int(parts[0]), int(parts[1]), int(parts[2])


def read_current_gradle() -> tuple[int, str]:
    content = GRADLE_FILE.read_text(encoding="utf-8")
    code_match = re.search(r"versionCode\s*=\s*(\d+)", content)
    name_match = re.search(r'versionName\s*=\s*"([^"]+)"', content)
    if not code_match or not name_match:
        raise RuntimeError("Could not find versionCode/versionName in app/build.gradle.kts")
    return int(code_match.group(1)), name_match.group(1)


def get_commits_since(last_tag: str) -> list[tuple[str, str]]:
    rng = f"{last_tag}..HEAD" if last_tag else "HEAD"
    raw = run_git("log", rng, "--no-merges", "--pretty=format:%s%x1f%b%x1e")
    commits: list[tuple[str, str]] = []
    for entry in raw.split("\x1e"):
        entry = entry.strip()
        if not entry:
            continue
        subject, _, body = entry.partition("\x1f")
        subject = subject.strip()
        if not subject or "[skip ci]" in subject or subject.startswith("chore(release):"):
            continue
        commits.append((subject, body.strip()))
    return commits


def decide_bump(commits: list[tuple[str, str]]) -> str:
    bump = "patch"
    for subject, body in commits:
        if "BREAKING CHANGE:" in body or "BREAKING-CHANGE:" in body:
            return "major"
        m = CONV_RE.match(subject)
        if m:
            if m.group("bang"):
                return "major"
            if m.group("type").lower() == "feat":
                bump = "minor"
    return bump


def format_bullet(subject: str) -> str:
    m = CONV_RE.match(subject)
    return f"• {m.group('desc').strip()}" if m else f"• {subject}"


def main() -> int:
    last_tag = run_git("describe", "--tags", "--abbrev=0", "--match", "v*")
    cur_code, cur_name = read_current_gradle()
    commits = get_commits_since(last_tag)

    bump_override = os.environ.get("BUMP_OVERRIDE", "auto").strip().lower()
    if bump_override in {"major", "minor", "patch"}:
        bump = bump_override
    else:
        bump = decide_bump(commits)

    major, minor, patch = parse_version(cur_name)
    if bump == "major":
        major, minor, patch = major + 1, 0, 0
    elif bump == "minor":
        minor, patch = minor + 1, 0
    else:
        patch += 1

    new_name = f"{major}.{minor}.{patch}"
    new_code = cur_code + 1
    new_tag = f"v{new_name}"

    if commits:
        in_app_lines = [format_bullet(subj) for subj, _ in commits]
        md_lines = [f"- {subj}" for subj, _ in commits]
    else:
        in_app_lines = [f"• Релиз {new_tag} (обновление сборки)."]
        md_lines = [f"- Релиз {new_tag} (обновление сборки)."]

    # Update app/build.gradle.kts
    gradle_text = GRADLE_FILE.read_text(encoding="utf-8")
    gradle_text = re.sub(r"versionCode\s*=\s*\d+", f"versionCode = {new_code}", gradle_text, count=1)
    gradle_text = re.sub(r'versionName\s*=\s*"[^"]+"', f'versionName = "{new_name}"', gradle_text, count=1)
    GRADLE_FILE.write_text(gradle_text, encoding="utf-8")

    # Update in-app changelog asset
    CHANGELOG_ASSET.parent.mkdir(parents=True, exist_ok=True)
    CHANGELOG_ASSET.write_text("\n".join(in_app_lines) + "\n", encoding="utf-8")

    # Write draft release notes (SHA-256 table appended by workflow after packaging)
    NOTES_FILE.parent.mkdir(parents=True, exist_ok=True)
    notes = (
        f"## open-fyt-launcher {new_tag} (versionCode {new_code})\n\n"
        f"### Что нового\n"
        + "\n".join(md_lines)
        + "\n"
    )
    NOTES_FILE.write_text(notes, encoding="utf-8")

    gh_out = os.environ.get("GITHUB_OUTPUT")
    if gh_out:
        with open(gh_out, "a", encoding="utf-8") as fh:
            fh.write(f"version_name={new_name}\n")
            fh.write(f"version_code={new_code}\n")
            fh.write(f"tag={new_tag}\n")
            fh.write(f"bump={bump}\n")
            fh.write(f"prev_tag={last_tag}\n")

    print(f"Bumped {cur_name} ({cur_code}) -> {new_name} ({new_code}) [{bump}]")
    return 0


if __name__ == "__main__":
    sys.exit(main())
