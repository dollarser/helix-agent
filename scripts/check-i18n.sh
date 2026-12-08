#!/usr/bin/env bash
set -euo pipefail

# HXA-069 (roadmap §10): the CI-runnable internationalization gate. Three independent checks:
#
#   1. Translation-key parity — the base fallback (values/*.xml) and the two locale
#      resource groups (values-en/*.xml, values-zh-rCN/*.xml) must define the EXACT same
#      set of <string>/<plurals>/<string-array> keys. A missing key in a locale (or an extra key
#      only a locale has) is a fail-closed error: a user in that locale would otherwise see a
#      resource-id crash or a silently-stale fallback.
#
#   2. No hardcoded user-visible CJK string literals — a small Kotlin string-literal scanner
#      (a character state machine that tracks line/block comments, "…" and """…""" strings and
#      '…' chars) flags any CJK (Han) character that appears inside a STRING LITERAL in
#      production source. Comments are deliberately ignored (developer-facing, not user-visible);
#      tests are excluded (fixture text is not shipped UI). After the HXA-069 migration every
#      user-visible string is a stringResource(R.string.*) reference (no CJK literal), so this
#      check passes and then guards against any NEW hardcoded CJK regressing in.
#
#   3. No raw executor diagnostic may flow into the chat's Compose-facing approval/timeline
#      sinks. Tool details are stable locale-independent protocol/audit data; the app boundary
#      must map them to a localized resource before calling setCardStateForCall/publishToolRow.
#
# Content that must NEVER be translated (Tool/schema names, Provider model IDs, URLs, protocol
# fields, audit types, stable error codes, Locale.ROOT normalization) is ASCII by construction
# and therefore invisible to the CJK scan — no allowlist entry is needed for it. If a genuinely
# non-translatable CJK literal must remain, add it to ALLOWLIST below with a one-line reason.

readonly project_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
export HELIX_PROJECT_ROOT="$project_root"

python3 <<'PY'
from __future__ import annotations

import os
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

root = Path(os.environ["HELIX_PROJECT_ROOT"]).resolve()
errors: list[str] = []

# (relative-path substring, literal substring, reason) — a CJK string literal is allowed only
# when BOTH the path and the literal match an entry. An empty literal substring ("") allowlists
# the whole file ("" in literal is always true) — used for files that are pure model/protocol
# content, never UI, where every string must stay byte-stable across locales.
ALLOWLIST: list[tuple[str, str, str]] = [
    ("mobileuse/MobileUseWorkflowManagement.kt", "密码|验证码|口令|密钥", "private-content classifier must match Chinese terms in every UI locale"),
    # Model-visible attachment injection (ADR-0014 §2/§4, HXA-049/055): the block labels and the
    # UNTRUSTED_MARKER are written into the model's user message and must be byte-stable across
    # locales so `model-visible ⇔ persisted` holds on history reconstruction. Translating them
    # would change the model request with the UI language.
    ("conversation/application/attachment/AttachmentContext.kt", "", "model-visible attachment injection; byte-stable across locales"),
    # Fixed, versioned DOM-extraction JS for browser_snapshot (SCRIPT_VERSION, pinned by
    # BrowserSnapshotScriptTest). The only CJK is a JS comment inside the versioned constant; the
    # script bytes must not change per locale.
    ("snapshot/BrowserSnapshotScript.kt", "", "fixed versioned pinned JS script; locale-independent"),
    ("snapshot/BrowserActionScript.kt", 'label.indexOf("密码")', "DOM password-field classifier; locale-independent matching, not UI text"),
]

# ── Check 1: translation-key parity (every module that ships a base fallback) ──────
# Resources are per-module (each has its own namespaced R), so EVERY module with a base
# values/*.xml must keep values-en and values-zh-rCN in exact key parity. Resource grouping
# is a file organization choice, not permission to omit translations. Android's explicitly
# non-translatable constants are excluded, in base and locales alike.


def resource_keys(directory: Path) -> set[str]:
    keys: set[str] = set()
    for path in sorted(directory.glob("*.xml")):
        try:
            elements = ET.parse(path).getroot()
        except ET.ParseError as error:
            errors.append(f"i18n: invalid XML in {path.relative_to(root)}: {error}")
            continue
        for element in elements:
            if element.tag not in {"string", "plurals", "string-array"} or element.get("translatable") == "false":
                continue
            key = element.get("name")
            if not key:
                errors.append(f"i18n: unnamed resource in {path.relative_to(root)}")
            elif key in keys:
                errors.append(f"i18n: duplicate resource {key} in {path.relative_to(root)}")
            else:
                keys.add(key)
    return keys


total_keys = 0
res_roots = sorted({
    p.parent.parent
    for p in root.glob("**/src/main/res/values/*.xml")
    if not {"build", ".claude"}.intersection(p.relative_to(root).parts)
})
for res_root in res_roots:
    rel_root = res_root.relative_to(root).as_posix()
    base_keys = resource_keys(res_root / "values")
    if not base_keys:
        continue
    total_keys += len(base_keys)
    for locale in ("values-en", "values-zh-rCN"):
        locale_directory = res_root / locale
        if not locale_directory.is_dir():
            errors.append(f"i18n: {locale} missing for module with base {rel_root}/values")
            continue
        locale_keys = resource_keys(locale_directory)
        missing = sorted(base_keys - locale_keys)
        extra = sorted(locale_keys - base_keys)
        if missing:
            errors.append(f"i18n: keys missing from {rel_root}/{locale}: {missing}")
        if extra:
            errors.append(f"i18n: keys in {rel_root}/{locale} absent from base: {extra}")

# ── Check 2: no hardcoded CJK string literals in production source ────────────────
# CJK Unified Ideographs + Extension A + Compatibility Ideographs.
HAN = re.compile(r"[㐀-䶿一-鿿豈-﫿]")


def extract_string_literals(text: str) -> list[tuple[int, str]]:
    """Return (start_line, content) for each Kotlin string/char literal, ignoring comments."""
    literals: list[tuple[int, str]] = []
    i, n, line = 0, len(text), 1
    state = "code"
    block_depth = 0
    start_line = 0
    buf: list[str] = []

    while i < n:
        c = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        if state == "code":
            if c == "\n":
                line += 1
            elif c == "/" and nxt == "/":
                state, i = "line", i + 2
                continue
            elif c == "/" and nxt == "*":
                state, block_depth, i = "block", 1, i + 2
                continue
            elif c == '"':
                if text.startswith('"""', i):
                    state, start_line, buf, i = "raw", line, [], i + 3
                else:
                    state, start_line, buf, i = "str", line, [], i + 1
                continue
            elif c == "'":
                state, start_line, buf, i = "char", line, [], i + 1
                continue
            i += 1
            continue
        if state == "line":
            if c == "\n":
                line += 1
                state = "code"
            i += 1
            continue
        if state == "block":
            if c == "\n":
                line += 1
            elif c == "/" and nxt == "*":
                block_depth += 1
                i += 2
                continue
            elif c == "*" and nxt == "/":
                block_depth -= 1
                i += 2
                if block_depth == 0:
                    state = "code"
                continue
            i += 1
            continue
        # str / raw / char: accumulate literal content
        if c == "\n":
            line += 1
        if c == "\\" and state in ("str", "char") and nxt:
            buf.extend((c, nxt))
            i += 2
            continue
        closing = (state == "raw" and text.startswith('"""', i)) or (
            state in ("str", "char") and c in ('"', "'")
        )
        if closing:
            literals.append((start_line, "".join(buf)))
            i += 3 if state == "raw" else 1
            state = "code"
            continue
        buf.append(c)
        i += 1
        continue
    return literals


def scan_files() -> list[Path]:
    files: list[Path] = []
    for pattern in (
        "app/src/*/kotlin/**/*.kt",
        "feature/*/src/*/kotlin/**/*.kt",
        "ui/*/src/*/kotlin/**/*.kt",
        "extensions/*/src/main/kotlin/**/*.kt",
        "runtime/*/src/main/kotlin/**/*.kt",
    ):
        files.extend(root.glob(pattern))
    seen: set[Path] = set()
    out: list[Path] = []
    for p in files:
        if p in seen:
            continue
        seen.add(p)
        rel = p.relative_to(root).as_posix()
        if "test" not in rel.lower():  # excludes /test/, androidTest*, *Test*.kt
            out.append(p)
    return sorted(out)


def allowed(rel: str, literal: str) -> bool:
    return any(pfx in rel and sub in literal for pfx, sub, _ in ALLOWLIST)


scanned = scan_files()
violations = 0
for path in scanned:
    rel = path.relative_to(root).as_posix()
    for start_line, content in extract_string_literals(path.read_text(encoding="utf-8")):
        if HAN.search(content) and not allowed(rel, content):
            excerpt = content.replace("\n", "\\n")
            if len(excerpt) > 48:
                excerpt = excerpt[:48] + "…"
            errors.append(f"i18n: hardcoded CJK string literal {rel}:{start_line}: {excerpt!r}")
            violations += 1

# ── Check 3: locale-independent executor details never cross into visible chat UI ─────
display_paths = (
    "feature/conversation/src/main/kotlin/com/hilex/feature/conversation/presentation/ChatToolPresentation.kt",
    "feature/conversation/src/main/kotlin/com/hilex/feature/conversation/presentation/ChatToolTimeline.kt",
    "app/src/main/kotlin/com/hilex/app/infrastructure/conversation/ConversationToolDisplay.kt",
)
for display_path in display_paths:
    display_text = (root / display_path).read_text(encoding="utf-8")
    for sink in ("setCardStateForCall", "publishToolRow"):
        # Inspect the actual display owners, not the old facade after the feature migration.
        # Persistence may retain raw diagnostic facts; these sinks may only receive mapped UI labels.
        pattern = re.compile(rf"{sink}\([\s\S]{{0,600}}?outcome\.detail")
        if pattern.search(display_text):
            errors.append(
                f"i18n: raw outcome.detail reaches user-visible {sink} in {display_path}; map it to a string resource first"
            )

if errors:
    print("Internationalization verification failed:", file=sys.stderr)
    for error in errors:
        print(f"- {error}", file=sys.stderr)
    print(f"  ({len(scanned)} production source files scanned; {violations} hardcoded CJK literals)", file=sys.stderr)
    raise SystemExit(1)

print(
    "Internationalization verification passed "
    f"({len(scanned)} production source files scanned; "
    f"{total_keys} resource keys in parity across base/en/zh-rCN)."
)
PY
