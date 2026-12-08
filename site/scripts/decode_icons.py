#!/usr/bin/env python3
"""Materialize the favicon files from base64 sidecars.

The favicon binaries (favicon.ico, icon-192.png, apple-touch-icon.png —
the PingPimp app icon) are committed as base64 sidecars under
site/public/b64/ so they can travel through text-only tooling. This
script decodes them into site/public/ before `astro build`, then removes
the sidecar directory so it never leaks into dist/.

Idempotent: if b64/manifest.json is absent (already decoded, or a local
build after decoding once) it exits 0 without touching anything.

Run from the repository root: python3 site/scripts/decode_icons.py
"""
import base64
import json
import os
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
PUBLIC = os.path.normpath(os.path.join(HERE, "..", "public"))
B64_DIR = os.path.join(PUBLIC, "b64")
MANIFEST = os.path.join(B64_DIR, "manifest.json")

if not os.path.isfile(MANIFEST):
    print("site/public/b64/manifest.json not found; nothing to decode")
    sys.exit(0)

with open(MANIFEST, encoding="utf-8") as fh:
    manifest = json.load(fh)

for dst, src in manifest.items():
    src_path = os.path.join(PUBLIC, src)
    dst_path = os.path.join(PUBLIC, dst)
    with open(src_path, "rb") as fh:
        raw = fh.read()
    data = base64.b64decode(raw)
    with open(dst_path, "wb") as fh:
        fh.write(data)
    print(f"decoded {dst} ({len(data)} bytes)")

shutil.rmtree(B64_DIR, ignore_errors=True)
print("removed sidecar dir site/public/b64")
