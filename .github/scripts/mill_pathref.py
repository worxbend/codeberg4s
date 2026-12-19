"""Resolve Mill PathRef JSON strings (Mill 1.1 4-field and Mill 1.4+ portable 5-field)."""

import os
from pathlib import Path
import re
import sys

_PATHREF_PREFIX = re.compile(r"^q?ref:v[0-9]+:[0-9a-fA-F]+:(?:[0-9a-fA-F]*:)?")


def _coursier_cache_dir() -> Path:
    override = os.environ.get("COURSIER_CACHE")
    if override:
        return Path(override)
    if sys.platform == "darwin":
        return Path.home() / "Library" / "Caches" / "Coursier" / "v1"
    xdg = os.environ.get("XDG_CACHE_HOME")
    base = Path(xdg) if xdg else Path.home() / ".cache"
    return base / "coursier" / "v1"


def _mill_out_dir(root: Path) -> Path:
    override = os.environ.get("MILL_OUTPUT_DIR")
    if not override:
        return root / "out"
    configured = Path(override)
    return configured if configured.is_absolute() else root / configured


def _expand_portable_path(raw_path: str, root: Path, ref: str) -> Path:
    for prefix, base in (
        ("$WORKSPACE/", root),
        ("$MILL_OUT/", _mill_out_dir(root)),
        ("$COURSIER/", _coursier_cache_dir()),
    ):
        if raw_path.startswith(prefix):
            suffix = raw_path[len(prefix):]
            if not suffix or suffix.startswith("/"):
                raise ValueError(f"malformed Mill PathRef: {ref!r}")
            return base / suffix
    if raw_path.startswith("$"):
        raise ValueError(f"unsupported Mill PathRef variable: {ref!r}")
    resolved = Path(raw_path)
    if not resolved.is_absolute():
        raise ValueError(f"malformed Mill PathRef: {ref!r}")
    return resolved


def resolve_pathref(ref: str, root: Path) -> Path:
    """Strip Mill's PathRef hash prefix and expand portable path variables."""
    if not isinstance(ref, str):
        raise ValueError(f"malformed Mill PathRef: {ref!r}")
    match = _PATHREF_PREFIX.match(ref)
    if match is None:
        raise ValueError(f"malformed Mill PathRef: {ref!r}")
    raw_path = ref[match.end():]
    if not raw_path:
        raise ValueError(f"malformed Mill PathRef: {ref!r}")
    return _expand_portable_path(raw_path, root, ref)
