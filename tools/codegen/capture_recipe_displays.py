#!/usr/bin/env python3
"""Capture authoritative vanilla recipe-book display entries from a real Paper 1.21.11 server.

What it does
------------
1. Connects the pure-Python protocol-774 bot (tools/server-bench/heavy_join_probe.py
   HeavyBot) to a locally running Paper 1.21.11 server (offline mode, bot is OP; the
   capture run used J:/MC-chajian/_testserver with ops.json granting RecipeProbe level 4).
2. For every recipe id in reference/mcdata/recipes/*.json (sorted), sends
   `recipe give @s <recipe-id>` and collects the ClientboundRecipeBookAdd (0x48) frame.
   Paper sends a frame with count=1 only for recipes that have a display; the entry bytes
   carry the authoritative display id + display payload + group + category + requirements
   + flags (notification/highlight).
3. Clears the book with `recipe take @s *` at the start and end.
4. Writes a JSON capture (entries: recipe -> {display_id, entry base64, frame_len};
   nodisplay list) and the compact MCRD1 binary consumed by gen-recipe-displays.py.

The 12 custom/special recipes produce no 0x48 frame (they have no RecipeDisplay):
armor_dye, banner_duplicate, book_cloning, decorated_pot, firework_rocket,
firework_star, firework_star_fade, map_cloning, map_extending, repair_item,
shield_decoration, tipped_arrow.

Usage (Paper must already be running on 127.0.0.1:25565 and ops.json must contain the
bot's offline UUID):
    python tools/codegen/capture_recipe_displays.py --port 25565 --name RecipeProbe \
        --out build/tmp/recipe_displays_capture.json \
        --bin tools/codegen/data/recipe_displays_capture.bin
"""
import argparse
import base64
import glob
import json
import os
import struct
import sys
import time
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "tools" / "server-bench"))
import heavy_join_probe as hj  # noqa: E402

RECIPE_DIRS = [
    Path("J:/MC-chajian/reference/mcdata/recipes"),
    REPO / "reference" / "mcdata" / "recipes",
]


def read_vi(b, off):
    v = 0
    s = 0
    while True:
        c = b[off]
        off += 1
        v |= (c & 0x7F) << s
        if not (c & 0x80):
            return v, off
        s += 7


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=25565)
    ap.add_argument("--name", default="RecipeProbe")
    ap.add_argument("--out", default=str(REPO / "build/tmp/recipe_displays_capture.json"))
    ap.add_argument("--bin", default=str(REPO / "tools/codegen/data/recipe_displays_capture.bin"))
    ap.add_argument("--settle", type=float, default=0.02)
    args = ap.parse_args()
    recipe_dir = next((d for d in RECIPE_DIRS if d.is_dir()), None)
    if recipe_dir is None:
        raise SystemExit("no reference/mcdata/recipes directory found")
    names = sorted(p.stem for p in recipe_dir.glob("*.json"))
    print("[capture] recipes:", len(names), flush=True)

    res = {"slug": "paper"}
    bot = hj.HeavyBot(args.port, 0, args.name, res, known_packs="core")
    bot.name = args.name
    bot.start()
    end = time.monotonic() + 30
    while time.monotonic() < end and not bot.ready.is_set() and bot.error is None and bot.is_alive():
        time.sleep(0.05)
    if not bot.ready.is_set():
        raise SystemExit("bot did not reach PLAY: %r" % (bot.error,))
    time.sleep(0.6)

    def collect(cmd, timeout=1.2):
        st = len(bot.packets)
        bot.command(cmd)
        t0 = time.monotonic()
        end = t0 + timeout
        last = 0.0
        hit = False
        while time.monotonic() < end:
            new = bot.packets[st:]
            if any(p[0] == 0x77 for p in new):
                if not hit:
                    hit = True
                    last = time.monotonic()
                if time.monotonic() - last >= args.settle:
                    break
            time.sleep(0.003)
        return [(p[0], p[1]) for p in bot.packets[st:]]

    collect("recipe take @s *")
    time.sleep(0.1)
    entries = {}
    nodisplay = []
    errors = []
    t_start = time.monotonic()
    for i, name in enumerate(names):
        rid = "minecraft:" + name
        new = collect("recipe give @s " + rid)
        bodies = [b for pid, b in new if pid == 0x48]
        if bodies:
            entry = None
            for b in bodies:
                cnt, off = read_vi(b, 0)
                if cnt == 1:
                    entry = b[off:-1]
                    break
            if entry is None:
                errors.append((rid, [len(x) for x in bodies]))
                continue
            did, _ = read_vi(entry, 0)
            entries[rid] = {"display_id": did,
                            "entry": base64.b64encode(entry).decode("ascii"),
                            "frame_len": len(entry)}
        else:
            nodisplay.append(rid)
        if (i + 1) % 200 == 0:
            print("[capture] %d/%d entries=%d nodisplay=%d elapsed=%.1fs"
                  % (i + 1, len(names), len(entries), len(nodisplay),
                     time.monotonic() - t_start), flush=True)
    collect("recipe take @s *")
    cap = {"captured_at": time.strftime("%Y-%m-%d %H:%M:%S"), "recipes": len(names),
           "entries": entries, "nodisplay": nodisplay, "errors": errors}
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(cap), encoding="utf-8")
    ids = sorted(set(entries) | set(nodisplay))
    blob = bytearray(b"MCRD1")
    blob += struct.pack("<I", len(ids))
    for rid in ids:
        rb = rid.encode("ascii")
        blob += struct.pack("<H", len(rb)) + rb
        e = entries.get(rid)
        if e is None:
            blob += struct.pack("<II", 0xFFFFFFFF, 0)
        else:
            raw = base64.b64decode(e["entry"])
            blob += struct.pack("<II", e["display_id"], len(raw)) + raw
    bpath = Path(args.bin)
    bpath.parent.mkdir(parents=True, exist_ok=True)
    bpath.write_bytes(bytes(blob))
    print("[capture] DONE entries=%d nodisplay=%d errors=%d json=%s bin=%s (%d bytes)"
          % (len(entries), len(nodisplay), len(errors), out, bpath, len(blob)))
    try:
        bot.close()
    except Exception:
        pass
    return 0 if not errors else 1


if __name__ == "__main__":
    sys.exit(main())
