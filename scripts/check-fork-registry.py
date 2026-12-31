#!/usr/bin/env python3
"""Verify ShizukuPlus fork module boundaries, single ownership, pureCore rules, and upstream footprint.

Usage:
  python3 scripts/check-fork-registry.py [--upstream <ref>] [--show-footprint]
"""

from __future__ import annotations

import argparse
import glob
import json
import os
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
REGISTRY_DIR = ROOT / "fork" / "registry"

FORBIDDEN_CORE_PATTERNS = [
    (re.compile(r"^\s*import\s+android\.", re.M), "Android SDK import"),
    (re.compile(r"^\s*import\s+androidx\.", re.M), "AndroidX import"),
    (re.compile(r"^\s*import\s+java\.io\.", re.M), "java.io import"),
    (re.compile(r"^\s*import\s+java\.nio\.", re.M), "java.nio import"),
    (re.compile(r"^\s*import\s+java\.security\.SecureRandom\b", re.M), "SecureRandom import"),
    (re.compile(r"^\s*import\s+kotlin\.random\.", re.M), "kotlin.random import"),
    (re.compile(r"\bSystem\.currentTimeMillis\s*\("), "System.currentTimeMillis() call"),
    (re.compile(r"\bSystem\.nanoTime\s*\("), "System.nanoTime() call"),
    (re.compile(r"\bUUID\.randomUUID\s*\("), "UUID.randomUUID() call"),
    (re.compile(r"\bFile\s*\("), "File() construction"),
]

HUNK_RE = re.compile(r"^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@")


def git(*args: str) -> str:
    res = subprocess.run(
        ["git", *args],
        cwd=ROOT,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        check=True,
    )
    return res.stdout


def load_manifests() -> list[dict]:
    paths = sorted(glob.glob(str(REGISTRY_DIR / "*.json")))
    if not paths:
        raise RuntimeError(f"No registry manifests found under {REGISTRY_DIR}")
    manifests = []
    for p in paths:
        with open(p, encoding="utf-8") as fh:
            data = json.load(fh)
        data["_file"] = os.path.relpath(p, ROOT)
        manifests.append(data)
    return manifests


def resolve_upstream_base(cli_ref: str | None, manifests: list[dict]) -> str:
    candidates = []
    if cli_ref:
        candidates.append(cli_ref)
    for m in manifests:
        base = m.get("upstreamBase")
        if base:
            candidates.append(base)
    candidates.extend(["upstream/master", "13.7.0.r3806"])
    for ref in candidates:
        try:
            sha = git("merge-base", ref, "HEAD").strip()
            if sha:
                return sha
        except subprocess.CalledProcessError:
            continue
    raise RuntimeError(f"Could not resolve upstream merge-base from candidates: {candidates}")


def matches_claim(rel_path: str, claim: str) -> bool:
    norm = claim.rstrip("/")
    return rel_path == norm or rel_path.startswith(norm + "/")


def diff_name_status(base: str) -> list[tuple[str, str]]:
    out = git("diff", "--name-status", "--no-renames", f"{base}..HEAD")
    entries = []
    for line in out.splitlines():
        if not line.strip():
            continue
        status, path = line.split("\t", 1)
        entries.append((status, path))
    return entries


def file_footprint(base: str, rel_path: str) -> tuple[int, int, int, list[str]]:
    out = git("diff", "--unified=0", f"{base}..HEAD", "--", rel_path)
    added = 0
    removed = 0
    hunks = 0
    added_lines: list[str] = []
    for line in out.splitlines():
        if HUNK_RE.match(line):
            hunks += 1
        elif line.startswith("+") and not line.startswith("+++"):
            added += 1
            added_lines.append(line[1:])
        elif line.startswith("-") and not line.startswith("---"):
            removed += 1
    return added, removed, hunks, added_lines


def check_pure_core(manifests: list[dict]) -> list[str]:
    errors = []
    for m in manifests:
        mid = m["id"]
        for core_dir in m.get("pureCorePaths", []):
            full_dir = ROOT / core_dir
            if not full_dir.exists():
                errors.append(f"[{mid}] pureCorePath does not exist: {core_dir}")
                continue
            kt_files = (
                [full_dir]
                if full_dir.is_file()
                else sorted(full_dir.rglob("*.kt"))
            )
            for kt in kt_files:
                rel = os.path.relpath(kt, ROOT)
                text = kt.read_text(encoding="utf-8")
                for pat, desc in FORBIDDEN_CORE_PATTERNS:
                    if pat.search(text):
                        errors.append(f"[{mid}] pureCore violation in {rel}: {desc}")
    return errors


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--upstream", default=None, help="Explicit upstream ref/SHA")
    parser.add_argument("--show-footprint", action="store_true", help="Print measured footprint table")
    args = parser.parse_args()

    manifests = load_manifests()
    base = resolve_upstream_base(args.upstream, manifests)
    changes = diff_name_status(base)

    errors: list[str] = []

    # Collect ownership claims and hook specs
    owned_by: dict[str, list[str]] = {}
    hook_specs: dict[str, tuple[str, dict, list[str]]] = {}

    for m in manifests:
        mid = m["id"]
        tags = m.get("markerTags", [mid])
        for field in ("paths", "packages", "workflows"):
            for claim in m.get(field, []):
                owned_by.setdefault(claim, []).append(mid)
        for hook_field in ("upstreamHooks", "legacyMigrationHooks"):
            for path, spec in m.get(hook_field, {}).items():
                if path in hook_specs:
                    prev_mid = hook_specs[path][0]
                    errors.append(f"Duplicate upstream hook registration for {path}: {prev_mid} and {mid}")
                hook_specs[path] = (mid, spec, tags)

    footprint_rows: list[tuple[str, int, int, int, str]] = []

    for status, rel_path in changes:
        if status == "A":
            owners = sorted(
                {
                    mid
                    for claim, mids in owned_by.items()
                    if matches_claim(rel_path, claim)
                    for mid in mids
                }
            )
            if len(owners) == 0:
                errors.append(f"Orphan added file (no owner in fork/registry): {rel_path}")
            elif len(owners) > 1:
                errors.append(f"Multiple owners for added file {rel_path}: {', '.join(owners)}")
        elif status == "M":
            if rel_path not in hook_specs:
                errors.append(f"Unregistered modified upstream file: {rel_path}")
                continue
            mid, spec, tags = hook_specs[rel_path]
            added, removed, hunks, added_lines = file_footprint(base, rel_path)
            footprint_rows.append((rel_path, added, removed, hunks, mid))
            max_added = spec.get("maxAdded")
            max_hunks = spec.get("maxHunks")
            if max_added is not None and added > max_added:
                errors.append(f"[{mid}] {rel_path}: added={added} exceeds maxAdded={max_added}")
            if max_hunks is not None and hunks > max_hunks:
                errors.append(f"[{mid}] {rel_path}: hunks={hunks} exceeds maxHunks={max_hunks}")
            if spec.get("requireMarker", False):
                if not any(f"fork({tag})" in line for line in added_lines for tag in tags):
                    tag_list = ", ".join(f"fork({t})" for t in tags)
                    errors.append(f"[{mid}] {rel_path}: missing seam marker ({tag_list}) in added lines")
        elif status == "D":
            if rel_path not in hook_specs:
                errors.append(f"Unregistered deleted upstream file: {rel_path}")

    # Warn if a registered hook is no longer modified (keeps registry tidy)
    modified_paths = {p for s, p in changes if s in ("M", "D")}
    for path, (mid, spec, _) in hook_specs.items():
        if path not in modified_paths and not spec.get("optional", False):
            errors.append(f"[{mid}] Stale upstreamHook (file matches upstream): {path}")

    errors.extend(check_pure_core(manifests))

    if args.show_footprint or errors:
        print(f"Upstream base: {base[:12]}")
        if footprint_rows:
            print("Upstream footprint (file | +added | -removed | hunks | module):")
            for p, a, r, h, mid in sorted(footprint_rows):
                print(f"  {p} | +{a} | -{r} | {h} hunks | {mid}")

    if errors:
        print("\nFork registry check FAILED:", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1

    print(f"fork-registry OK ({len(changes)} changed files vs {base[:12]}, {len(footprint_rows)} upstream hooks)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
