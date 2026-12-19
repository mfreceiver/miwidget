#!/usr/bin/env python3
"""Shared checks for scripts/check.sh and scripts/check_test.py."""

from __future__ import annotations

import json
import os
import re
import subprocess
import sys
import unicodedata
import xml.etree.ElementTree as ET
from collections import Counter, defaultdict
from pathlib import Path
from urllib.parse import unquote, urlparse

FORBIDDEN_NAMES = {"local.properties", "keystore.properties"}
FORBIDDEN_SUFFIXES = (".keystore", ".jks", ".apk")
FORBIDDEN_PREFIXES = ("docs-private/", "docs/业务数据")
BINARY_SUFFIXES = (
    ".png", ".jpg", ".jpeg", ".webp", ".gif", ".ico",
    ".jar", ".zip", ".apk", ".so", ".pb", ".pdf",
)

SECRET_PATTERNS = [
    ("observer token", re.compile(r"grpo-[A-Za-z0-9_-]{16,}")),
    ("API sk- token", re.compile(r"sk-[A-Za-z0-9_-]{20,}")),
    ("AWS access key", re.compile(r"AKIA[0-9A-Z]{16}")),
    ("private key block", re.compile(r"-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----")),
]

SALT_KEYS = {"miwidget.chelaileSalt", "miwidget.chelaileSaltKey"}
SALT_PROP_LINE_RE = re.compile(
    r"^\s*miwidget(?:\\\.|\.)chelaileSalt(?:Key)?(?:\s*[:=]\s*|\s+)(.*)$"
)
VER_SUBJECT_RE = re.compile(r"A newer version of ([^\s]+) than ")
PKG_PREFIX = "com.mar.miwidget."
PROP_WS = " \t\f"


def _git_nul_list(cwd: Path, *args: str) -> list[str]:
    raw = subprocess.check_output(["git", *args], cwd=cwd)
    return [p.decode("utf-8", errors="surrogateescape") for p in raw.split(b"\0") if p]


def _is_placeholder(val: str) -> bool:
    s = val.strip()
    return s == "" or (s.startswith("<") and s.endswith(">"))


def _load_convert(raw: str) -> str:
    """Decode java.util.Properties.loadConvert escapes (\t \r \n \f \\uXXXX and \\X -> X)."""
    out: list[str] = []
    i = 0
    n = len(raw)
    while i < n:
        c = raw[i]
        if c != "\\":
            out.append(c)
            i += 1
            continue
        i += 1
        if i >= n:
            break
        esc = raw[i]
        i += 1
        if esc == "u":
            hex_digits = raw[i : i + 4]
            if len(hex_digits) < 4 or not all(ch in "0123456789abcdefABCDEF" for ch in hex_digits):
                raise ValueError(f"Malformed \\uxxxx escape near \\u{hex_digits}")
            out.append(chr(int(hex_digits, 16)))
            i += 4
        elif esc == "t":
            out.append("\t")
        elif esc == "r":
            out.append("\r")
        elif esc == "n":
            out.append("\n")
        elif esc == "f":
            out.append("\f")
        else:
            out.append(esc)
    return "".join(out)


def _parse_properties(text: str) -> tuple[list[tuple[int, str, str]], list[str]]:
    """
    Parse text following OpenJDK java.util.Properties.LineReader / load() rules exactly,
    including empty continuation lines followed by comments, \\f whitespace, and \\uXXXX escapes.
    Returns ([(lineno, decoded_key, decoded_val), ...], [errors...]).
    """
    entries: list[tuple[int, str, str]] = []
    errors: list[str] = []

    skip_white_space = True
    is_comment_line = False
    is_new_line = True
    appended_line_begin = False
    preceding_backslash = False
    eof_empty_entry = False
    skip_lf = False
    line_buf: list[str] = []
    start_no = 1
    cur_no = 1

    def emit_logical(logical: str, lineno: int) -> None:
        if not logical:
            return
        key_end = 0
        has_sep = False
        esc = False
        n_log = len(logical)
        while key_end < n_log:
            ch = logical[key_end]
            if ch in ("=", ":") and not esc:
                has_sep = True
                break
            if ch in PROP_WS and not esc:
                break
            esc = (ch == "\\") and not esc
            key_end += 1

        val_start = key_end
        if has_sep:
            val_start += 1
        else:
            while val_start < n_log and logical[val_start] in PROP_WS:
                val_start += 1
            if val_start < n_log and logical[val_start] in ("=", ":"):
                val_start += 1
        while val_start < n_log and logical[val_start] in PROP_WS:
            val_start += 1

        raw_key = logical[:key_end]
        raw_val = logical[val_start:]
        try:
            key = _load_convert(raw_key)
            val = _load_convert(raw_val)
            entries.append((lineno, key, val))
        except ValueError as exc:
            errors.append(f"{lineno}: {exc}")

    i = 0
    n = len(text)
    while i < n:
        c = text[i]
        i += 1
        if skip_lf:
            skip_lf = False
            if c == "\n":
                eof_empty_entry = False
                continue
        if skip_white_space:
            if c in PROP_WS:
                eof_empty_entry = False
                continue
            if not appended_line_begin and c in ("\r", "\n"):
                eof_empty_entry = False
                cur_no += 1
                if c == "\r":
                    skip_lf = True
                continue
            skip_white_space = False
            appended_line_begin = False
        if is_new_line:
            is_new_line = False
            if c in ("#", "!"):
                is_comment_line = True
                eof_empty_entry = False
                continue
        if c not in ("\n", "\r"):
            if not is_comment_line:
                if not line_buf:
                    start_no = cur_no
                line_buf.append(c)
                preceding_backslash = (c == "\\") and not preceding_backslash
                eof_empty_entry = len(line_buf) == 1 and preceding_backslash
        else:
            cur_no += 1
            if c == "\r":
                skip_lf = True
            if is_comment_line or not line_buf:
                is_comment_line = False
                is_new_line = True
                skip_white_space = True
                appended_line_begin = False
                line_buf.clear()
                preceding_backslash = False
                eof_empty_entry = False
                continue
            if preceding_backslash:
                line_buf.pop()
                skip_white_space = True
                appended_line_begin = True
                preceding_backslash = False
                if not line_buf:
                    is_new_line = True
                    eof_empty_entry = True
                else:
                    eof_empty_entry = False
            else:
                emit_logical("".join(line_buf), start_no)
                line_buf.clear()
                is_new_line = True
                skip_white_space = True
                preceding_backslash = False
                eof_empty_entry = False

    if not is_comment_line:
        if line_buf:
            if preceding_backslash:
                line_buf.pop()
            if line_buf:
                emit_logical("".join(line_buf), start_no)
            elif eof_empty_entry:
                entries.append((start_no, "", ""))
        elif eof_empty_entry:
            entries.append((start_no, "", ""))

    return entries, errors


def scan_secret_text(source_label: str, text: str, check_properties: bool = False) -> list[str]:
    violations: list[str] = []
    for lineno, line in enumerate(re.split(r"\r\n|\n|\r", text), start=1):
        for label, pat in SECRET_PATTERNS:
            if pat.search(line):
                violations.append(f"Potential {label} in {source_label}:{lineno}")
        if not check_properties:
            m = SALT_PROP_LINE_RE.match(line)
            if m and not _is_placeholder(m.group(1)):
                violations.append(f"Non-placeholder chelaile salt value in {source_label}:{lineno}")

    if check_properties:
        entries, parse_errors = _parse_properties(text)
        for err in parse_errors:
            violations.append(f"Malformed properties escape in {source_label}:{err}")
        for lineno, key, val in entries:
            for label, pat in SECRET_PATTERNS:
                if pat.search(key) or pat.search(val):
                    violations.append(f"Potential {label} in {source_label}:{lineno}")
            if key in SALT_KEYS and not _is_placeholder(val):
                violations.append(f"Non-placeholder chelaile salt property in {source_label}:{lineno}")
    return violations


def _git_staged_raw_records(root: Path) -> list[tuple[str, str, str]]:
    """Return [(new_mode, new_oid, path), ...] for staged A/C/M/T (no rename folding)."""
    raw = subprocess.check_output(
        ["git", "diff", "--cached", "--raw", "--no-renames", "--diff-filter=ACMT", "-z"],
        cwd=root,
    )
    tokens = [t.decode("utf-8", errors="surrogateescape") for t in raw.split(b"\0") if t]
    records: list[tuple[str, str, str]] = []
    idx = 0
    while idx + 1 < len(tokens):
        meta = tokens[idx]
        path = tokens[idx + 1]
        idx += 2
        if not meta.startswith(":"):
            raise RuntimeError(f"Unexpected git diff --raw record header: {meta!r}")
        fields = meta[1:].split(" ")
        if len(fields) < 5:
            raise RuntimeError(f"Unexpected git diff --raw fields: {fields!r}")
        new_mode = fields[1]
        new_oid = fields[3]
        records.append((new_mode, new_oid, path))
    return records


def _git_index_symlinks(root: Path) -> list[tuple[str, str]]:
    """Return [(oid, path), ...] for all symlink entries (mode 120000) in the git index."""
    raw = subprocess.check_output(["git", "ls-files", "-s", "-z"], cwd=root)
    symlinks: list[tuple[str, str]] = []
    for entry in raw.split(b"\0"):
        if not entry:
            continue
        meta_b, _, path_b = entry.partition(b"\t")
        parts = meta_b.decode("ascii").split(" ")
        if parts and parts[0] == "120000":
            symlinks.append((parts[1], path_b.decode("utf-8", errors="surrogateescape")))
    return symlinks


def check_secrets_and_hygiene(root: Path, self_rel: str = "scripts/check_lib.py") -> tuple[bool, list[str]]:
    tracked = _git_nul_list(root, "ls-files", "-z")
    untracked = _git_nul_list(root, "ls-files", "-z", "--others", "--exclude-standard")
    staged_records = _git_staged_raw_records(root)
    deleted_tracked = set(_git_nul_list(root, "diff", "--name-only", "--diff-filter=D", "-z"))

    all_candidates = sorted(set(tracked + untracked))
    violations: list[str] = []

    staged_paths = [p for _, _, p in staged_records]
    for path in sorted(set(tracked + staged_paths)):
        lower_path = path.lower()
        base = lower_path.rsplit("/", 1)[-1]
        if base in FORBIDDEN_NAMES or lower_path.endswith(FORBIDDEN_SUFFIXES) or path.startswith(FORBIDDEN_PREFIXES):
            violations.append(f"Forbidden file tracked or staged in git: {path}")

    skip_files = {self_rel, "scripts/check.sh", "scripts/check_test.py"}

    for rel in all_candidates:
        if rel in deleted_tracked:
            continue
        full = root / rel
        # Always check symlinks FIRST, ignoring BINARY_SUFFIXES and skip_files!
        if os.path.islink(full):
            try:
                raw_target = os.readlink(os.fsencode(full))
                target = raw_target.decode("utf-8")
            except UnicodeDecodeError:
                violations.append(f"Non-UTF-8 symlink target in {rel}")
                continue
            except OSError as exc:
                violations.append(f"Cannot read symlink {rel}: {exc}")
                continue
            violations.extend(scan_secret_text(f"symlink:{rel}", target, check_properties=False))
            continue

        if rel in skip_files or rel.lower().endswith(BINARY_SUFFIXES):
            continue
        if not os.path.lexists(full):
            violations.append(f"Expected file missing on disk: {rel}")
            continue
        if full.is_dir():
            violations.append(f"Unexpected directory/gitlink entry in worktree: {rel}")
            continue
        try:
            raw = full.read_bytes()
        except OSError as exc:
            violations.append(f"Cannot read {rel}: {exc}")
            continue
        try:
            text = raw.decode("utf-8")
        except UnicodeDecodeError:
            violations.append(f"Non-UTF-8 unexpected file in {rel}")
            continue
        violations.extend(
            scan_secret_text(rel, text, check_properties=rel.lower().endswith((".properties", ".example")))
        )

    for new_mode, new_oid, rel in staged_records:
        if new_mode == "160000":
            violations.append(f"Staged gitlink/submodule entry not allowed: {rel}")
            continue
        if new_mode == "120000":
            try:
                raw = subprocess.check_output(["git", "cat-file", "-p", new_oid], cwd=root)
                target = raw.decode("utf-8")
            except (subprocess.CalledProcessError, UnicodeDecodeError) as exc:
                violations.append(f"Cannot inspect staged symlink {rel}: {exc}")
                continue
            violations.extend(scan_secret_text(f"staged-symlink:{rel}", target, check_properties=False))
            continue
        if rel in skip_files or rel.lower().endswith(BINARY_SUFFIXES):
            continue
        try:
            raw = subprocess.check_output(["git", "cat-file", "-p", new_oid], cwd=root)
            text = raw.decode("utf-8")
        except (subprocess.CalledProcessError, UnicodeDecodeError) as exc:
            violations.append(f"Cannot inspect staged blob {rel}: {exc}")
            continue
        violations.extend(
            scan_secret_text(f"staged:{rel}", text, check_properties=rel.lower().endswith((".properties", ".example")))
        )

    index_symlinks = _git_index_symlinks(root)
    for oid, rel in index_symlinks:
        try:
            raw = subprocess.check_output(["git", "cat-file", "-p", oid], cwd=root)
            target = raw.decode("utf-8")
        except (subprocess.CalledProcessError, UnicodeDecodeError) as exc:
            violations.append(f"Cannot inspect index symlink {rel}: {exc}")
            continue
        violations.extend(scan_secret_text(f"index-symlink:{rel}", target, check_properties=False))

    summary = [
        f"checked {len(all_candidates)} worktree entries, {len(staged_records)} staged entries, "
        f"{len(index_symlinks)} index symlinks, 0 issues."
    ]
    if violations:
        return False, violations
    return True, summary


def _java_hex_digit(ch: str) -> int:
    """Match OpenJDK Character.digit(char, 16) for BMP UTF-16 code units."""
    cp = ord(ch)
    if cp > 0xFFFF:
        return -1
    if 0x30 <= cp <= 0x39:
        return cp - 0x30
    if 0x41 <= cp <= 0x46:
        return cp - 0x41 + 10
    if 0x61 <= cp <= 0x66:
        return cp - 0x61 + 10
    if 0xFF21 <= cp <= 0xFF26:
        return cp - 0xFF21 + 10
    if 0xFF41 <= cp <= 0xFF46:
        return cp - 0xFF41 + 10
    return unicodedata.decimal(ch, -1)


def _preprocess_java_unicode_escapes(text: str) -> str:
    """Decode JLS §3.3 \\u+XXXX escapes matching OpenJDK UnicodeReader backslash & Character.digit(16) rules."""
    out: list[str] = []
    i = 0
    n = len(text)
    out_bs = 0
    last_from_unicode = False
    while i < n:
        c = text[i]
        if c == "\\":
            eligible = last_from_unicode or (out_bs % 2 == 0)
            if eligible and i + 1 < n and text[i + 1] == "u":
                j = i + 1
                while j < n and text[j] == "u":
                    j += 1
                hex_part = text[j : j + 4]
                if len(hex_part) == 4:
                    digits = [_java_hex_digit(ch) for ch in hex_part]
                    if all(d >= 0 for d in digits):
                        val = (digits[0] << 12) | (digits[1] << 8) | (digits[2] << 4) | digits[3]
                        decoded = chr(val)
                        out.append(decoded)
                        i = j + 4
                        if decoded == "\\":
                            out_bs += 1
                            last_from_unicode = True
                        else:
                            out_bs = 0
                            last_from_unicode = False
                        continue
            out.append(c)
            out_bs += 1
            last_from_unicode = False
            i += 1
        else:
            out.append(c)
            out_bs = 0
            last_from_unicode = False
            i += 1
    return "".join(out)


def _is_java_identifier_ignorable(ch: str) -> bool:
    cp = ord(ch)
    return (
        cp <= 0x0008
        or 0x000E <= cp <= 0x001B
        or 0x007F <= cp <= 0x009F
        or unicodedata.category(ch) == "Cf"
    )


def tokenize_jvm_source(text: str, is_kotlin: bool = True) -> list[tuple[str, str]]:
    """
    Tokenize Kotlin or Java source into ('ID'|'DOT'|'OTHER', value).
    - Kotlin: supports nested /* ... */, multi-dollar raw/regular strings ($$"..."/$$\"\"\"...\"\"\"),
      4+ trailing quotes in raw strings, and `${...}` interpolations.
    - Java: pre-decodes JLS §3.3 \\uXXXX escapes, non-nested /* ... */, text block escapes,
      and NEVER interprets `${...}` interpolation.
    """
    src = text if is_kotlin else _preprocess_java_unicode_escapes(text)
    tokens: list[tuple[str, str]] = []
    # Stack frames: ("CODE", interp_depth) or ("STR", is_raw, dollar_len)
    stack: list[tuple] = [("CODE", 0)]
    i = 0
    n = len(src)

    while i < n:
        frame = stack[-1]
        if frame[0] == "CODE":
            interp_depth = frame[1]
            c = src[i]
            nxt = src[i + 1] if i + 1 < n else ""
            if c.isspace() or (not is_kotlin and _is_java_identifier_ignorable(c)):
                i += 1
                continue
            if c == "/" and nxt == "/":
                i += 2
                while i < n and src[i] not in ("\n", "\r"):
                    i += 1
                continue
            if c == "/" and nxt == "*":
                i += 2
                depth = 1
                while i < n and depth > 0:
                    if is_kotlin and src[i] == "/" and i + 1 < n and src[i + 1] == "*":
                        depth += 1
                        i += 2
                    elif src[i] == "*" and i + 1 < n and src[i + 1] == "/":
                        depth -= 1
                        i += 2
                    else:
                        i += 1
                continue
            if c == "'":
                i += 1
                while i < n and src[i] != "\n":
                    if src[i] == "\\" and i + 1 < n:
                        i += 2
                    elif src[i] == "'":
                        i += 1
                        break
                    else:
                        i += 1
                tokens.append(("OTHER", "CHAR"))
                continue
            if is_kotlin and c == "$":
                k = i
                while k < n and src[k] == "$":
                    k += 1
                if src.startswith('"""', k):
                    dollar_len = k - i
                    stack.append(("STR", True, dollar_len))
                    tokens.append(("OTHER", "STR"))
                    i = k + 3
                    continue
                if k < n and src[k] == '"':
                    dollar_len = k - i
                    stack.append(("STR", False, dollar_len))
                    tokens.append(("OTHER", "STR"))
                    i = k + 1
                    continue
            if src.startswith('"""', i):
                stack.append(("STR", True, 1))
                tokens.append(("OTHER", "STR"))
                i += 3
                continue
            if c == '"':
                stack.append(("STR", False, 1))
                tokens.append(("OTHER", "STR"))
                i += 1
                continue
            if c == "{":
                stack[-1] = ("CODE", interp_depth + 1)
                tokens.append(("OTHER", "{"))
                i += 1
                continue
            if c == "}":
                if interp_depth > 0 and len(stack) > 1:
                    if interp_depth == 1:
                        stack.pop()
                    else:
                        stack[-1] = ("CODE", interp_depth - 1)
                tokens.append(("OTHER", "}"))
                i += 1
                continue
            if is_kotlin and c == "`":
                j = i + 1
                while j < n and src[j] != "`" and src[j] != "\n":
                    j += 1
                tokens.append(("ID", src[i + 1 : j]))
                i = j + 1 if j < n and src[j] == "`" else j
                continue
            if c == ".":
                tokens.append(("DOT", "."))
                i += 1
                continue
            if c.isalpha() or c == "_" or (not is_kotlin and c == "$"):
                ident_chars = [src[i]]
                j = i + 1
                while j < n:
                    ch = src[j]
                    if not is_kotlin and _is_java_identifier_ignorable(ch):
                        j += 1
                        continue
                    if ch.isalnum() or ch == "_" or (not is_kotlin and ch == "$"):
                        ident_chars.append(ch)
                        j += 1
                        continue
                    break
                tokens.append(("ID", "".join(ident_chars)))
                i = j
                continue
            tokens.append(("OTHER", c))
            i += 1
        else:
            _, is_raw, dollar_len = frame
            if is_kotlin:
                if is_raw:
                    if src.startswith('"""', i):
                        j = i + 3
                        while j < n and src[j] == '"':
                            j += 1
                        stack.pop()
                        tokens.append(("OTHER", "STR"))
                        i = j
                        continue
                    if src[i] == "$":
                        k = i
                        while k < n and src[k] == "$":
                            k += 1
                        m = k - i
                        if m >= dollar_len and k < n and src[k] == "{":
                            stack.append(("CODE", 1))
                            tokens.append(("OTHER", "${"))
                            i = k + 1
                            continue
                        i = k
                        continue
                    i += 1
                else:
                    c = src[i]
                    if c == "\\":
                        i += 2 if i + 1 < n else 1
                        continue
                    if c == '"':
                        stack.pop()
                        tokens.append(("OTHER", "STR"))
                        i += 1
                        continue
                    if c == "$":
                        k = i
                        while k < n and src[k] == "$":
                            k += 1
                        m = k - i
                        if m >= dollar_len and k < n and src[k] == "{":
                            stack.append(("CODE", 1))
                            tokens.append(("OTHER", "${"))
                            i = k + 1
                            continue
                        i = k
                        continue
                    i += 1
            else:
                # Java: no ${...} interpolation; text blocks still obey \ escapes.
                if is_raw:
                    if src[i] == "\\":
                        i += 2 if i + 1 < n else 1
                        continue
                    if src.startswith('"""', i):
                        stack.pop()
                        tokens.append(("OTHER", "STR"))
                        i += 3
                        continue
                    i += 1
                else:
                    c = src[i]
                    if c == "\\":
                        i += 2 if i + 1 < n else 1
                        continue
                    if c == '"':
                        stack.pop()
                        tokens.append(("OTHER", "STR"))
                        i += 1
                        continue
                    i += 1
    return tokens


def _extract_dotted_chains(tokens: list[tuple[str, str]]) -> tuple[str | None, list[list[str]]]:
    """Return (package_name, list_of_dotted_identifier_chains), including trailing wildcard '*'."""
    pkg_name: str | None = None
    chains: list[list[str]] = []
    n = len(tokens)
    i = 0
    while i < n:
        kind, val = tokens[i]
        if kind == "ID":
            chain = [val]
            j = i
            while j + 2 < n and tokens[j + 1] == ("DOT", "."):
                if tokens[j + 2][0] == "ID":
                    chain.append(tokens[j + 2][1])
                    j += 2
                elif tokens[j + 2] == ("OTHER", "*"):
                    chain.append("*")
                    j += 2
                    break
                else:
                    break
            prev_tok = tokens[i - 1] if i > 0 else None
            if val == "package" and pkg_name is None and j + 1 < n and tokens[j + 1][0] == "ID" and len(chain) == 1:
                k = j + 1
                p_segs = [tokens[k][1]]
                while k + 2 < n and tokens[k + 1] == ("DOT", ".") and tokens[k + 2][0] == "ID":
                    p_segs.append(tokens[k + 2][1])
                    k += 2
                pkg_name = ".".join(p_segs)
                i = k + 1
                continue
            if prev_tok != ("DOT", ".") and len(chain) > 1:
                chains.append(chain)
            i = j + 1
        else:
            i += 1
    return pkg_name, chains


def _is_layer(pkg_name: str, layer: str) -> bool:
    short = pkg_name.removeprefix(PKG_PREFIX) if pkg_name.startswith(PKG_PREFIX) else pkg_name
    return short == layer or short.startswith(layer + ".")


def _target_pkg_from_chain(chain: list[str], known_pkgs: set[str] | None = None) -> str | None:
    if len(chain) < 4 or chain[:3] != ["com", "mar", "miwidget"]:
        return None
    # 最后一段只能是被引用的类型/函数/属性或通配符 `*`，不能当作包名段；
    # 避免顶层成员（如 `ui.dialog` 函数）被同名子包（`ui.dialog`）吞并。
    segs: list[str] = []
    for seg in chain[3:-1]:
        if not seg or seg[0].isupper() or seg == "*":
            break
        segs.append(seg)
    if not segs:
        return "com.mar.miwidget"
    if known_pkgs is not None:
        for end in range(len(segs), 0, -1):
            candidate = PKG_PREFIX + ".".join(segs[:end])
            if candidate in known_pkgs:
                return candidate
        if "com.mar.miwidget" in known_pkgs:
            return "com.mar.miwidget"
    return PKG_PREFIX + ".".join(segs)


def _is_forbidden_core_chain(chain: list[str]) -> bool:
    return (
        chain[0] in ("android", "androidx")
        or chain[:2] == ["com", "android"]
        or chain[:3] == ["com", "google", "android"]
    )


def check_source_dependencies(root: Path) -> tuple[bool, list[str], list[str]]:
    violations: list[str] = []

    known_pkgs: set[str] = set()
    core_src = root / "core" / "src"
    if core_src.exists():
        for p in sorted(core_src.rglob("*")):
            if not p.is_file() or p.suffix not in (".kt", ".java"):
                continue
            tokens = tokenize_jvm_source(p.read_text(encoding="utf-8"), is_kotlin=(p.suffix == ".kt"))
            core_pkg, chains = _extract_dotted_chains(tokens)
            if core_pkg and p.relative_to(core_src).parts[:1] == ("main",):
                known_pkgs.add(core_pkg)
            for chain in chains:
                if _is_forbidden_core_chain(chain):
                    violations.append(
                        f":core contains Android reference {'.'.join(chain)!r} in {p.relative_to(root)}"
                    )

    parsed_files: list[tuple[str, list[list[str]]]] = []
    for variant in ("main", "debug", "release"):
        app_dir = root / "app" / "src" / variant
        if not app_dir.exists():
            continue
        for p in sorted(app_dir.rglob("*")):
            if not p.is_file() or p.suffix not in (".kt", ".java"):
                continue
            tokens = tokenize_jvm_source(p.read_text(encoding="utf-8"), is_kotlin=(p.suffix == ".kt"))
            pkg, chains = _extract_dotted_chains(tokens)
            if not pkg:
                continue
            known_pkgs.add(pkg)
            parsed_files.append((pkg, chains))

    deps: dict[str, set[str]] = defaultdict(set)
    for pkg, chains in parsed_files:
        for chain in chains:
            tgt = _target_pkg_from_chain(chain, known_pkgs)
            if not tgt or tgt == pkg:
                continue
            deps[pkg].add(tgt)

    for pkg, targets in sorted(deps.items()):
        for tgt in sorted(targets):
            if _is_layer(pkg, "data") and (_is_layer(tgt, "work") or _is_layer(tgt, "ui")):
                violations.append(
                    f"Layer violation: {pkg.removeprefix(PKG_PREFIX)} references {tgt.removeprefix(PKG_PREFIX)}"
                )
            if _is_layer(pkg, "config") and (
                _is_layer(tgt, "ui") or _is_layer(tgt, "data") or _is_layer(tgt, "work")
            ):
                violations.append(
                    f"Layer violation: {pkg.removeprefix(PKG_PREFIX)} references {tgt.removeprefix(PKG_PREFIX)}"
                )

    visited: set[str] = set()
    stack: set[str] = set()
    cycles: list[str] = []

    def dfs(u: str, path: list[str]) -> None:
        visited.add(u)
        stack.add(u)
        for v in sorted(deps.get(u, ())):
            if v in stack:
                cycles.append(" -> ".join(x.removeprefix(PKG_PREFIX) for x in path[path.index(v) :] + [v]))
            elif v not in visited:
                dfs(v, path + [v])
        stack.remove(u)

    for k in sorted(deps):
        if k not in visited:
            dfs(k, [k])

    return len(violations) == 0, violations, cycles


def verify_junit_dir(report_dir: Path, label: str) -> tuple[bool, str]:
    required_attrs = ("tests", "failures", "errors", "skipped")
    files = sorted(report_dir.glob("TEST-*.xml"))
    if not files:
        return False, f"No XML test reports found for {label} ({report_dir})"

    tests = failures = errors = skipped = 0
    for path in files:
        root = ET.parse(path).getroot()
        for attr in required_attrs:
            if attr not in root.attrib:
                return False, f"Missing required attribute {attr!r} in {path}"
        s_tests = int(root.attrib["tests"])
        s_failures = int(root.attrib["failures"])
        s_errors = int(root.attrib["errors"])
        s_skipped = int(root.attrib["skipped"])

        cases = root.findall(".//testcase")
        c_failures = sum(1 for tc in cases if tc.find("failure") is not None)
        c_errors = sum(1 for tc in cases if tc.find("error") is not None)
        c_skipped = sum(1 for tc in cases if tc.find("skipped") is not None)
        if len(cases) != s_tests or c_failures != s_failures or c_errors != s_errors or c_skipped != s_skipped:
            return (
                False,
                f"Inconsistent XML test summary vs testcase nodes in {path}: "
                f"attrs=({s_tests},{s_failures},{s_errors},{s_skipped}) "
                f"nodes=({len(cases)},{c_failures},{c_errors},{c_skipped})",
            )
        tests += s_tests
        failures += s_failures
        errors += s_errors
        skipped += s_skipped

    if tests == 0 or failures > 0 or errors > 0 or skipped > 0:
        return (
            False,
            f"{label} tests invalid: suites={len(files)}, tests={tests}, "
            f"failures={failures}, errors={errors}, skipped={skipped}",
        )
    return True, f"{label} -> {len(files)} suites, {tests} tests, 0 failures, 0 errors, 0 skipped"


def _file_uri_to_path(uri_str: str) -> Path | None:
    parsed = urlparse(uri_str)
    if parsed.scheme == "file":
        return Path(unquote(parsed.path))
    return None


def _normalize_sarif_uri(root: Path, artifact_loc: dict, base_map: dict) -> str:
    raw_uri = artifact_loc.get("uri", "")
    base_id = artifact_loc.get("uriBaseId")
    if base_id and base_id in base_map:
        base_uri = base_map[base_id].get("uri", "")
        base_path = _file_uri_to_path(base_uri)
        if base_path is not None:
            candidate = (base_path / unquote(raw_uri)).resolve()
            try:
                return candidate.relative_to(root).as_posix()
            except ValueError:
                pass
    direct_path = _file_uri_to_path(raw_uri)
    if direct_path is not None:
        try:
            return direct_path.resolve().relative_to(root).as_posix()
        except ValueError:
            pass
    return raw_uri


def verify_sarif_baseline(root: Path, sarif_path: Path, baseline_path: Path) -> tuple[bool, list[str]]:
    root = root.resolve()
    sarif = json.loads(sarif_path.read_text(encoding="utf-8"))
    baseline = json.loads(baseline_path.read_text(encoding="utf-8"))

    version_rules = set(baseline.get("versionCheckRules", []))
    expected: Counter[tuple[str, str, str, str, str]] = Counter()
    for entry in baseline.get("entries", []):
        rule_bucket = "VERSION_CHECK" if entry["ruleId"] in version_rules else entry["ruleId"]
        key = (
            rule_bucket,
            entry["level"],
            entry["uri"],
            entry["snippet"],
            entry.get("subject", ""),
        )
        expected[key] += int(entry["count"])

    actual: Counter[tuple[str, str, str, str, str]] = Counter()
    errors: list[tuple[str, str, str, str]] = []
    for run in sarif.get("runs", []):
        base_map = run.get("originalUriBaseIds", {})
        for r in run.get("results", []):
            rule_id = r.get("ruleId", "")
            level = r.get("level", "warning")
            locs = r.get("locations", [])
            uri = ""
            snippet = ""
            if locs:
                phys = locs[0].get("physicalLocation", {})
                uri = _normalize_sarif_uri(root, phys.get("artifactLocation", {}), base_map)
                snippet = phys.get("region", {}).get("snippet", {}).get("text", "").strip()
            msg = r.get("message", {}).get("text", "")
            m = VER_SUBJECT_RE.search(msg)
            subject = m.group(1) if m else ""
            if level == "error":
                errors.append((rule_id, uri, snippet, subject))
            rule_bucket = "VERSION_CHECK" if rule_id in version_rules else rule_id
            actual[(rule_bucket, level, uri, snippet, subject)] += 1

    if errors:
        return False, ["Lint errors found in SARIF report:"] + [f"  - {e}" for e in errors]

    new_or_increased = [
        (key, expected.get(key, 0), cnt)
        for key, cnt in sorted(actual.items())
        if cnt > expected.get(key, 0)
    ]
    resolved_deterministic = []
    missing_version_checks = 0
    for key, cnt in sorted(expected.items()):
        cur = actual.get(key, 0)
        if cur < cnt:
            if key[0] == "VERSION_CHECK":
                missing_version_checks += cnt - cur
            else:
                resolved_deterministic.append((key, cnt, cur))

    messages: list[str] = []
    if new_or_increased:
        messages.append("New or increased lint warnings outside baseline:")
        for key, exp_c, cur_c in new_or_increased:
            messages.append(
                f"  - {key[0]} @ {key[2]} subject={key[4]!r} (expected <= {exp_c}, actual {cur_c}): {key[3]!r}"
            )
    if resolved_deterministic:
        messages.append("Deterministic lint warnings were resolved; update scripts/lint-baseline.json:")
        for key, exp_c, cur_c in resolved_deterministic:
            messages.append(
                f"  - {key[0]} @ {key[2]} subject={key[4]!r} (baseline {exp_c}, actual {cur_c}): {key[3]!r}"
            )
    if messages:
        return False, messages

    return True, [
        f"0 lint errors, {sum(actual.values())} warnings within baseline "
        f"(baseline={sum(expected.values())}, offline-skipped version checks={missing_version_checks})."
    ]


def main(argv: list[str], root: Path | None = None) -> int:
    root = root or Path(__file__).resolve().parent.parent
    cmd = argv[1] if len(argv) > 1 else ""
    if cmd == "secrets":
        ok, msgs = check_secrets_and_hygiene(root)
        for msg in msgs:
            print(("  OK: " if ok else "  - ") + msg, file=sys.stdout if ok else sys.stderr)
        return 0 if ok else 1
    if cmd == "deps":
        ok, violations, cycles = check_source_dependencies(root)
        if not ok or cycles:
            if violations:
                print("ERROR: Dependency hygiene violations:", file=sys.stderr)
                for v in violations:
                    print(f"  - {v}", file=sys.stderr)
            if cycles:
                print(f"ERROR: {len(cycles)} :app package cycles detected:", file=sys.stderr)
                for c in cycles:
                    print(f"  - {c}", file=sys.stderr)
            return 1
        print("  OK: :core source free of Android references, data/config downward bounds & 0 :app package cycles respected.")
        return 0
    if cmd == "junit":
        ok1, m1 = verify_junit_dir(root / "core/build/test-results/test", ":core")
        if ok1:
            print(f"  OK: {m1}")
        else:
            print(f"ERROR: {m1}", file=sys.stderr)
            return 1
        ok2, m2 = verify_junit_dir(root / "app/build/test-results/testDebugUnitTest", ":app")
        if ok2:
            print(f"  OK: {m2}")
        else:
            print(f"ERROR: {m2}", file=sys.stderr)
            return 1
        return 0
    if cmd == "sarif":
        ok, msgs = verify_sarif_baseline(
            root,
            root / "app/build/reports/lint-results-debug.sarif",
            root / "scripts/lint-baseline.json",
        )
        for m in msgs:
            print(("  OK: " if ok else "") + m, file=sys.stdout if ok else sys.stderr)
        return 0 if ok else 1
    print("Usage: check_lib.py <secrets|deps|junit|sarif>", file=sys.stderr)
    return 2


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
