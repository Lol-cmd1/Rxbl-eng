#!/usr/bin/env python3
"""
rbx_scan.py: static compatibility scanner for BloxForge.

Reads binary .rbxl maps (pure Python, no dependencies) and compares what the
maps USE against what the engine source MENTIONS. Output is a ranked list of
likely gaps, so work can be prioritised by real maps instead of guesses.

Usage:
    python3 rbx_scan.py <engine_src_dir> <out_dir> map1.rbxl [map2.rbxl ...]

Limits (be honest about them):
  * "Supported" means "the name appears as a string literal in engine source".
    It is a triage signal, not proof that the API works.
  * Only LZ4 chunks are decoded. zstd chunks are reported, not decoded.
  * Only string-typed properties are read (Name, Source, MeshId, ...).
"""
import json
import os
import re
import struct
import sys
from collections import Counter, defaultdict


# --------------------------------------------------------------------------
# LZ4 block decoder (pure python)
# --------------------------------------------------------------------------
def lz4_block_decompress(src: bytes, uncompressed_size: int) -> bytes:
    out = bytearray()
    i = 0
    n = len(src)
    while i < n:
        token = src[i]
        i += 1
        lit_len = token >> 4
        if lit_len == 15:
            while True:
                b = src[i]
                i += 1
                lit_len += b
                if b != 255:
                    break
        out += src[i:i + lit_len]
        i += lit_len
        if i >= n:
            break
        offset = src[i] | (src[i + 1] << 8)
        i += 2
        match_len = token & 0x0F
        if match_len == 15:
            while True:
                b = src[i]
                i += 1
                match_len += b
                if b != 255:
                    break
        match_len += 4
        start = len(out) - offset
        if offset >= match_len:
            out += out[start:start + match_len]
        else:
            for k in range(match_len):  # overlapping copy
                out.append(out[start + k])
    if uncompressed_size and len(out) != uncompressed_size:
        raise ValueError(f"lz4 size mismatch {len(out)} != {uncompressed_size}")
    return bytes(out)


# --------------------------------------------------------------------------
# rbxl chunk reader
# --------------------------------------------------------------------------
MAGIC = b"<roblox!\x89\xff\x0d\x0a\x1a\x0a"


def read_chunks(data: bytes):
    if not data.startswith(MAGIC):
        raise ValueError("not a binary rbxl")
    version, class_count, inst_count = struct.unpack_from("<HII", data, 14)
    pos = 32
    chunks = []
    warnings = []
    while pos + 16 <= len(data):
        name = data[pos:pos + 4]
        comp_len, uncomp_len = struct.unpack_from("<II", data, pos + 4)
        pos += 16
        if comp_len == 0:
            payload = data[pos:pos + uncomp_len]
            pos += uncomp_len
        else:
            raw = data[pos:pos + comp_len]
            pos += comp_len
            if raw[:4] == b"\x28\xb5\x2f\xfd":
                warnings.append(f"chunk {name!r} is zstd (not decoded by this tool)")
                payload = None
            else:
                try:
                    payload = lz4_block_decompress(raw, uncomp_len)
                except Exception as e:  # noqa
                    warnings.append(f"chunk {name!r} lz4 failed: {e}")
                    payload = None
        chunks.append((name.decode("ascii", "replace").strip("\x00 "), payload))
        if name.startswith(b"END"):
            break
    return version, class_count, inst_count, chunks, warnings


def read_str(buf, pos):
    (ln,) = struct.unpack_from("<I", buf, pos)
    pos += 4
    return buf[pos:pos + ln], pos + ln


def read_referents(buf, pos, n):
    planes = [buf[pos + k * n: pos + (k + 1) * n] for k in range(4)]
    vals = []
    for i in range(n):
        v = (planes[0][i] << 24) | (planes[1][i] << 16) | (planes[2][i] << 8) | planes[3][i]
        v = (v >> 1) ^ -(v & 1)  # zigzag
        vals.append(v)
    acc = 0
    out = []
    for v in vals:
        acc += v
        out.append(acc)
    return out, pos + 4 * n


ASSET_RE = re.compile(rb"(?:rbxassetid://|[?&]id=)(\d{4,})", re.I)

ASSET_PROPS = {
    "MeshId", "TextureID", "TextureId", "Texture", "SoundId", "ColorMap",
    "NormalMap", "RoughnessMap", "MetalnessMap", "SkyboxBk", "SkyboxDn",
    "SkyboxFt", "SkyboxLf", "SkyboxRt", "SkyboxUp", "Image", "AnimationId",
    "SoundGroup", "MeshID", "Graphic",
}


class Place:
    def __init__(self):
        self.class_of = {}           # referent -> class name
        self.name_of = {}            # referent -> Name
        self.parent_of = {}          # referent -> parent referent
        self.class_counts = Counter()
        self.class_refs = {}         # classId -> (className, [referents])
        self.scripts = []            # dict(referent, class, name, source, path)
        self.asset_refs = defaultdict(set)   # prop name -> set(ids)
        self.warnings = []
        self.format_version = 0

    def path_of(self, ref):
        parts = []
        seen = 0
        while ref in self.name_of and seen < 64:
            parts.append(self.name_of[ref])
            ref = self.parent_of.get(ref, -1)
            seen += 1
            if ref == -1:
                break
        return ".".join(reversed(parts))


def parse_place(path):
    data = open(path, "rb").read()
    place = Place()
    version, class_count, inst_count, chunks, warns = read_chunks(data)
    place.format_version = version
    place.warnings += warns

    # pass 1: INST
    for name, payload in chunks:
        if name == "INST" and payload:
            class_id, = struct.unpack_from("<I", payload, 0)
            cname_b, pos = read_str(payload, 4)
            pos += 1  # object format
            (n,) = struct.unpack_from("<I", payload, pos)
            pos += 4
            refs, pos = read_referents(payload, pos, n)
            cname = cname_b.decode("utf-8", "replace")
            place.class_refs[class_id] = (cname, refs)
            place.class_counts[cname] += n
            for r in refs:
                place.class_of[r] = cname

    # pass 2: PROP / PRNT
    pending_sources = []
    for name, payload in chunks:
        if not payload:
            continue
        if name == "PROP":
            class_id, = struct.unpack_from("<I", payload, 0)
            pname_b, pos = read_str(payload, 4)
            ptype = payload[pos]
            pos += 1
            pname = pname_b.decode("utf-8", "replace")
            cname, refs = place.class_refs.get(class_id, ("?", []))
            if ptype == 1:  # string
                vals = []
                try:
                    for _ in refs:
                        s, pos = read_str(payload, pos)
                        vals.append(s)
                except Exception:
                    vals = []
                if pname == "Name":
                    for r, v in zip(refs, vals):
                        place.name_of[r] = v.decode("utf-8", "replace")
                elif pname == "Source" and cname in ("Script", "LocalScript", "ModuleScript"):
                    for r, v in zip(refs, vals):
                        pending_sources.append((r, cname, v))
                if pname in ASSET_PROPS or pname.endswith(("Id", "ID", "Map")):
                    for v in vals:
                        for m in ASSET_RE.finditer(v):
                            place.asset_refs[f"{cname}.{pname}"].add(m.group(1).decode())
            else:
                # non-string (e.g. Content type): regex the raw bytes for asset ids
                if pname in ASSET_PROPS or pname.endswith(("Id", "ID", "Map")):
                    for m in ASSET_RE.finditer(payload[pos:]):
                        place.asset_refs[f"{cname}.{pname}"].add(m.group(1).decode())
        elif name == "PRNT":
            pos = 1
            (n,) = struct.unpack_from("<I", payload, pos)
            pos += 4
            children, pos = read_referents(payload, pos, n)
            parents, pos = read_referents(payload, pos, n)
            for c, p in zip(children, parents):
                place.parent_of[c] = p

    for r, cname, src in pending_sources:
        place.scripts.append({
            "ref": r,
            "class": cname,
            "name": place.name_of.get(r, "?"),
            "path": place.path_of(r),
            "source": src.decode("utf-8", "replace"),
            "bytes": len(src),
        })
    return place


# --------------------------------------------------------------------------
# Engine-source side: what names does the engine mention?
# --------------------------------------------------------------------------
LITERAL_RE = re.compile(r'"([A-Za-z_][A-Za-z0-9_]*)"')


def collect_engine_literals(src_dir):
    lits = set()
    per_file = {}
    for root, _, files in os.walk(src_dir):
        for f in files:
            if f.endswith(".kt"):
                text = open(os.path.join(root, f), encoding="utf-8", errors="replace").read()
                found = set(LITERAL_RE.findall(text))
                per_file[f] = found
                lits |= found
    return lits, per_file


def collect_getservice_handled(luau_runtime_path):
    text = open(luau_runtime_path, encoding="utf-8", errors="replace").read()
    m = re.search(r'"GetService"\s*->\s*NativeFn\s*\{.*?else\s*->\s*place\.root', text, re.S)
    block = m.group(0) if m else ""
    return set(re.findall(r'"([A-Za-z]+)"\s*->', block))


# --------------------------------------------------------------------------
# Luau static usage extraction
# --------------------------------------------------------------------------
STRIP_COMMENTS = re.compile(r"--\[(=*)\[.*?\]\1\]|--[^\n]*", re.S)
GETSERVICE_RE = re.compile(r'GetService\s*\(\s*["\']([A-Za-z0-9_]+)["\']\s*\)')
METHOD_RE = re.compile(r":([A-Za-z_][A-Za-z0-9_]*)\s*[\(\"'{]")
SIGNAL_RE = re.compile(r"\.([A-Za-z_][A-Za-z0-9_]*)\s*:\s*(?:Connect|Once|Wait|ConnectParallel)\b")
INSTNEW_RE = re.compile(r'Instance\.new\s*\(\s*["\']([A-Za-z0-9_]+)["\']')
STDLIB_RE = re.compile(r"\b(string|table|math|task|os|coroutine|utf8|bit32|buffer|debug)\.([A-Za-z_][A-Za-z0-9_]*)")
USERDEF_RE = re.compile(
    r"function\s+[A-Za-z_][\w\.]*[:.]([A-Za-z_]\w*)\s*\(|([A-Za-z_]\w*)\s*=\s*function\s*\(|function\s+([A-Za-z_]\w*)\s*\(")


def analyse_scripts(scripts):
    services = Counter()
    methods = Counter()
    signals = Counter()
    inst_new = Counter()
    stdlib = Counter()
    user_defined = set()
    for s in scripts:
        code = STRIP_COMMENTS.sub("", s["source"])
        services.update(GETSERVICE_RE.findall(code))
        methods.update(METHOD_RE.findall(code))
        signals.update(SIGNAL_RE.findall(code))
        inst_new.update(INSTNEW_RE.findall(code))
        stdlib.update(f"{a}.{b}" for a, b in STDLIB_RE.findall(code))
        for m in USERDEF_RE.finditer(code):
            user_defined.update(x for x in m.groups() if x)
    return services, methods, signals, inst_new, stdlib, user_defined


def rank_missing(counter, literals, ignore=frozenset()):
    rows = []
    for name, cnt in counter.most_common():
        if name in ignore:
            continue
        if name not in literals:
            rows.append((name, cnt))
    return rows


# --------------------------------------------------------------------------
# Report
# --------------------------------------------------------------------------
def top(rows, n=25):
    return [{"name": a, "count": b} for a, b in rows[:n]]


def scan_one(path, literals, svc_handled):
    place = parse_place(path)
    scripts = place.scripts
    services, methods, signals, inst_new, stdlib, user_def = analyse_scripts(scripts)

    class_missing = rank_missing(place.class_counts, literals)
    svc_missing = [(n, c) for n, c in services.most_common() if n not in svc_handled]
    meth_missing = rank_missing(methods, literals, ignore=user_def)
    sig_missing = rank_missing(signals, literals, ignore=user_def)
    new_missing = rank_missing(inst_new, literals)
    std_missing = [(n, c) for n, c in stdlib.most_common()
                   if n.split(".", 1)[1] not in literals]

    by_class = Counter(s["class"] for s in scripts)
    by_root = Counter((s["path"].split(".")[0] if s["path"] else "?") for s in scripts)
    empty = sum(1 for s in scripts if s["bytes"] == 0)

    return {
        "file": os.path.basename(path),
        "format_version": place.format_version,
        "instances": sum(place.class_counts.values()),
        "classes": len(place.class_counts),
        "class_histogram_top": place.class_counts.most_common(25),
        "scripts": {
            "total": len(scripts),
            "by_class": dict(by_class),
            "by_top_level_container": dict(by_root.most_common()),
            "empty_source": empty,
            "total_lines": sum(s["source"].count("\n") + 1 for s in scripts),
        },
        "asset_refs_unique": {k: len(v) for k, v in sorted(place.asset_refs.items())},
        "asset_refs_total_unique": len(set().union(*place.asset_refs.values())) if place.asset_refs else 0,
        "usage": {
            "services_used": services.most_common(30),
            "stdlib_used_top": stdlib.most_common(30),
        },
        "likely_gaps": {
            "classes_in_map_not_in_engine": top(class_missing),
            "services_not_in_GetService": top(svc_missing),
            "methods_no_literal_match": top(meth_missing, 40),
            "signals_no_literal_match": top(sig_missing),
            "instance_new_classes_no_match": top(new_missing),
            "stdlib_no_match": top(std_missing),
        },
        "warnings": place.warnings,
    }


def md_table(rows, headers=("Name", "Count")):
    if not rows:
        return "_none found_\n"
    out = [f"| {headers[0]} | {headers[1]} |", "|---|---|"]
    for r in rows:
        out.append(f"| `{r['name']}` | {r['count']} |")
    return "\n".join(out) + "\n"


def to_markdown(rep):
    g = rep["likely_gaps"]
    s = rep["scripts"]
    lines = [f"## {rep['file']}", ""]
    lines.append(f"- Instances: **{rep['instances']:,}** across **{rep['classes']}** classes")
    lines.append(f"- Scripts: **{s['total']}** ({s['total_lines']:,} lines), by class {s['by_class']}")
    lines.append(f"- Scripts by top-level container: {s['by_top_level_container']}")
    lines.append(f"- Scripts with empty Source (bytecode-only or stripped): **{s['empty_source']}**")
    lines.append(f"- Unique asset ids referenced: **{rep['asset_refs_total_unique']}** {rep['asset_refs_unique']}")
    if rep["warnings"]:
        lines.append(f"- Warnings: {rep['warnings']}")
    lines += ["", "### Most common classes", ""]
    lines.append(", ".join(f"`{c}` x{n}" for c, n in rep["class_histogram_top"]))
    lines += ["", "### Classes in the map with no mention in engine source", "", md_table(g["classes_in_map_not_in_engine"])]
    lines += ["### Services used by scripts but not handled by `GetService`", "", md_table(g["services_not_in_GetService"])]
    lines += ["### Methods called by scripts with no literal match in engine source", "",
              "(user-defined methods are excluded; some may be false positives)", "",
              md_table(g["methods_no_literal_match"])]
    lines += ["### Signals connected by scripts with no literal match", "", md_table(g["signals_no_literal_match"])]
    lines += ["### `Instance.new` classes with no match", "", md_table(g["instance_new_classes_no_match"])]
    lines += ["### Standard-library functions with no match", "", md_table(g["stdlib_no_match"])]
    lines.append("")
    return "\n".join(lines)


def main():
    if len(sys.argv) < 4:
        print(__doc__)
        sys.exit(1)
    engine_dir, out_dir, *maps = sys.argv[1:]
    os.makedirs(out_dir, exist_ok=True)
    literals, _ = collect_engine_literals(engine_dir)
    runtime = os.path.join(engine_dir, "engine", "LuauRuntime.kt")
    svc_handled = collect_getservice_handled(runtime)
    reports = []
    for m in maps:
        print(f"scanning {m} ...", flush=True)
        reports.append(scan_one(m, literals, svc_handled))
    with open(os.path.join(out_dir, "scan_report.json"), "w") as f:
        json.dump(reports, f, indent=2)
    md = ["# Map compatibility scan", "",
          f"Engine literals indexed: {len(literals):,}. GetService names handled: {len(svc_handled)}.", "",
          "> Triage signal only. 'No match' means the name never appears as a string literal in the engine source.", ""]
    md += [to_markdown(r) for r in reports]
    with open(os.path.join(out_dir, "scan_report.md"), "w") as f:
        f.write("\n".join(md))
    print("done")


if __name__ == "__main__":
    main()
