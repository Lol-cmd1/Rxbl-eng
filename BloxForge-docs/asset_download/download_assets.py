#!/usr/bin/env python3
"""
download_assets.py: bulk-download the Roblox assets a place references, for
importing into BloxForge as local assets (files named by asset id).

Roblox requires authentication for asset downloads (unauthenticated requests
return 401). Two ways to authenticate, API key preferred:

  ROBLOX_API_KEY   a Creator Hub API key. Uses the current endpoint
                   https://apis.roblox.com/asset-delivery-api/v1/assetId/<id>
                   (returns JSON with a "location" that is fetched next).
  ROBLOSECURITY    your .ROBLOSECURITY cookie. Uses the legacy endpoint
                   https://assetdelivery.roblox.com/v1/asset/?id=<id>.
                   Treat this like a password: it gives access to your account.

Standard library only.

Usage:
    export ROBLOX_API_KEY='<key>'              # or: export ROBLOSECURITY='<cookie value>'
    python3 download_assets.py ids/map1_Hm_asset_ids.txt ids/map2_some_game_asset_ids.txt -o assets_out --zip

Input files: one asset id per line (first column, tab/space separated). Lines
starting with '#' are ignored.

Output:
    assets_out/<id>.<ext>      downloaded file (extension sniffed from the bytes)
    assets_out/failed.tsv      id <TAB> reason (HTTP code etc.) for everything that failed
    assets_out.zip             with --zip, ready to import

Notes:
  * Private or moderated assets return 401/403/404 and cannot be downloaded.
    Only download assets you own or are allowed to use.
  * A "Decal" asset id returns a small XML wrapper that points to the real image
    id. This script follows that one hop and saves the image under the ORIGINAL id.
  * Existing files are skipped, so you can re-run after a failure.
"""
import argparse
import concurrent.futures as cf
import os
import re
import sys
import time
import urllib.error
import urllib.request
import zipfile

BASE = "https://assetdelivery.roblox.com"
NEW_BASE = "https://apis.roblox.com/asset-delivery-api/v1/assetId/"
UA = "Roblox/WinInet"
ID_IN_URL = re.compile(rb"(?:rbxassetid://|[?&]id=|/asset/\?id=)(\d{3,})", re.I)


def sniff_ext(b: bytes) -> str:
    if b.startswith(b"version "):
        return "mesh"
    if b.startswith(b"\x89PNG"):
        return "png"
    if b.startswith(b"\xff\xd8\xff"):
        return "jpg"
    if b.startswith(b"OggS"):
        return "ogg"
    if b.startswith(b"ID3") or (len(b) > 1 and b[0] == 0xFF and (b[1] & 0xE0) == 0xE0):
        return "mp3"
    if b.startswith(b"RIFF") and b[8:12] == b"WAVE":
        return "wav"
    if b.startswith(b"RIFF") and b[8:12] == b"WEBP":
        return "webp"
    if b.startswith(b"DDS "):
        return "dds"
    if b.startswith(b"<roblox!"):
        return "rbxm"
    if b.lstrip()[:8].lower().startswith(b"<roblox"):
        return "rbxmx"
    return "bin"


def decal_target(b: bytes):
    """If b is a small XML wrapper (Decal/Texture asset), return the image id inside it."""
    head = b.lstrip()[:16].lower()
    if not head.startswith(b"<roblox") or len(b) > 200_000:
        return None
    m = ID_IN_URL.search(b)
    return m.group(1).decode() if m else None


def http_get(url, cookie, timeout=20, api_key=None):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    if api_key:
        req.add_header("x-api-key", api_key)
    elif cookie:
        req.add_header("Cookie", cookie if cookie.startswith(".ROBLOSECURITY=") else f".ROBLOSECURITY={cookie}")
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def asset_url(asset_id, api_key):
    return f"{NEW_BASE}{asset_id}" if api_key else f"{BASE}/v1/asset/?id={asset_id}"


def fetch_bytes(asset_id, cookie, api_key=None, retries=3):
    """Returns (bytes|None, reason|None)."""
    last = "unknown"
    for attempt in range(retries + 1):
        try:
            body = http_get(asset_url(asset_id, api_key), cookie, api_key=api_key)
            if body[:1] == b"{":  # JSON with a CDN location, like the app handles
                import json
                loc = json.loads(body.decode("utf-8", "replace")).get("location", "")
                if loc.startswith("http"):
                    body = http_get(loc, None)
                else:
                    return None, "API error / no location"
            if not body:
                return None, "empty body"
            return body, None
        except urllib.error.HTTPError as e:
            last = f"HTTP {e.code}"
            if e.code in (401, 403, 404):
                return None, last + ("" if (cookie or api_key) else " (no credentials)")
            if e.code == 429 or 500 <= e.code < 600:
                retry_after = e.headers.get("Retry-After")
                time.sleep(float(retry_after) if retry_after and retry_after.isdigit() else 1.5 * (2 ** attempt))
                continue
            return None, last
        except (urllib.error.URLError, TimeoutError, OSError) as e:
            last = f"network: {type(e).__name__}"
            time.sleep(1.0 * (2 ** attempt))
    return None, last


def download_one(asset_id, out_dir, cookie, api_key=None):
    for f in os.listdir(out_dir):
        if f.startswith(asset_id + "."):
            return asset_id, "skip", None
    data, reason = fetch_bytes(asset_id, cookie, api_key)
    if data is None:
        return asset_id, "fail", reason
    inner = decal_target(data)
    if inner:
        data2, reason2 = fetch_bytes(inner, cookie, api_key)
        if data2 is None:
            return asset_id, "fail", f"decal wrapper -> {inner}: {reason2}"
        data = data2
    ext = sniff_ext(data)
    with open(os.path.join(out_dir, f"{asset_id}.{ext}"), "wb") as fh:
        fh.write(data)
    return asset_id, "ok", ext


def read_ids(paths):
    ids = []
    seen = set()
    for p in paths:
        for line in open(p, encoding="utf-8", errors="replace"):
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            tok = re.split(r"[\s,]+", line)[0]
            if tok.isdigit() and tok not in seen:
                seen.add(tok)
                ids.append(tok)
    return ids


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("id_files", nargs="+")
    ap.add_argument("-o", "--out", default="assets_out")
    ap.add_argument("-j", "--workers", type=int, default=4)
    ap.add_argument("--zip", action="store_true", help="also write <out>.zip")
    args = ap.parse_args()

    cookie = os.environ.get("ROBLOSECURITY", "").strip()
    api_key = os.environ.get("ROBLOX_API_KEY", "").strip()
    os.makedirs(args.out, exist_ok=True)
    ids = read_ids(args.id_files)
    mode = "API key (new endpoint)" if api_key else ("cookie (legacy endpoint)" if cookie else "NONE")
    print(f"{len(ids)} unique ids; auth: {mode}; workers: {args.workers}")
    if mode == "NONE":
        print("WARNING: no credentials set. Roblox returns 401 for unauthenticated asset requests,"
              " so most downloads will fail. Set ROBLOX_API_KEY or ROBLOSECURITY.")

    ok = skip = 0
    failed = []
    with cf.ThreadPoolExecutor(max_workers=max(1, args.workers)) as ex:
        futs = [ex.submit(download_one, i, args.out, cookie, api_key) for i in ids]
        for n, fut in enumerate(cf.as_completed(futs), 1):
            i, status, info = fut.result()
            if status == "ok":
                ok += 1
            elif status == "skip":
                skip += 1
            else:
                failed.append((i, info))
            if n % 25 == 0 or n == len(ids):
                print(f"  {n}/{len(ids)}  ok={ok} skipped={skip} failed={len(failed)}", flush=True)

    with open(os.path.join(args.out, "failed.tsv"), "w") as f:
        for i, why in sorted(failed, key=lambda x: int(x[0])):
            f.write(f"{i}\t{why}\n")
    reasons = {}
    for _, why in failed:
        key = why.split(":")[0]
        reasons[key] = reasons.get(key, 0) + 1
    print(f"done: ok={ok} skipped={skip} failed={len(failed)} {reasons if reasons else ''}")

    if args.zip:
        zpath = args.out.rstrip("/\\") + ".zip"
        with zipfile.ZipFile(zpath, "w", zipfile.ZIP_STORED) as z:
            for f in sorted(os.listdir(args.out)):
                if f != "failed.tsv":
                    z.write(os.path.join(args.out, f), f)
        print("wrote", zpath)


if __name__ == "__main__":
    sys.exit(main())
