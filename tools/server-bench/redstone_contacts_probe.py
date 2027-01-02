#!/usr/bin/env python3
"""Pressure/contact regression using the real update queue and a private world in memory."""
from __future__ import annotations

import argparse
from pathlib import Path

from redstone_round2_probe import Probe, Runner, Y


def run(dll: Path, region: Path) -> int:
    p = Probe(dll, region)
    r = Runner()
    try:
        plate = p.state_of("light_weighted_pressure_plate", power="0")
        tw = p.state_of("tripwire", attached="false", disarmed="false", east="false",
                        north="false", powered="false", south="false", west="false")
        stone = p.state_of("stone")
        # No placement notification, like terrain first loaded from a save.
        at = (-11, Y, -12)
        def silent(pos, state):
            assert p.lib.mc_store_apply_silent(p.store, *pos, state) == 1

        silent((-11, Y - 1, -12), stone)
        silent(at, plate)
        # Each remote player's feet overlap four different cells. The last player
        # touches only the corner of this plate, across both negative block edges.
        far = [(1024 + 2 * i, Y, 1024) for i in range(4095)]
        corner = (-11.1, Y + 0.0625, -12.1)
        p.set_entities(far + [corner])
        p.step()
        r.check("last of 4096 players touches a loaded plate at a corner",
                p.part(*at, "power") == "1")
        p.set_entities(far[:300] + [corner] * 7)
        p.step()
        r.check("weighted count includes players beyond 256", p.part(*at, "power") == "7")
        p.set_entities([corner] * 4096)
        p.step()
        r.check("crowded plate saturates at 15", p.part(*at, "power") == "15")
        p.set_entities([(-11.21, Y, -12.1), (-11.1, Y + 0.5, -12.1),
                        (-11.1, Y - 0.02, -12.1), (float("nan"), Y, -12.1),
                        (-11, float("inf"), -12), (-11, Y, -1e50)])
        p.step()
        r.check("release even when feet still overlap the larger tripwire box",
                p.get(*at) == plate)
        silent(at, tw)
        p.set_entities(far + [(-11.25, Y + 0.25, -12.25)])
        p.step()
        r.check("unattached loaded wire catches the last player's edge",
                p.part(*at, "powered") == "true")
        p.set_entities([])
        p.step(9)
        r.check("wire holds for nine more ticks", p.part(*at, "powered") == "true")
        p.step()
        r.check("wire releases on its own tenth tick", p.part(*at, "powered") == "false")
        silent(at, 0)

        # More locations than both old 64-cell lists and the old 256 timer notes.
        # Spacing also prevents neighboring wires from making a failed case pass.
        floor = [(x, Y + h, z) for h in (4, 8) for x in range(-14, 15, 2)
                 for z in range(-14, 15, 2)]
        for x, y, z in floor:
            p.put(x, y - 1, z, stone)
            p.put(x, y, z, plate)
            p.put(x, y + 2, z, tw)
        p.step(2)

        def check_grid(label, plate_power, wire_power):
            count_p = sum(p.part(x, y, z, "power") == plate_power for x, y, z in floor)
            count_w = sum(p.part(x, y + 2, z, "powered") == wire_power for x, y, z in floor)
            r.check(label, count_p == count_w == len(floor),
                    f"plates={count_p} wires={count_w} expected={len(floor)} each")

        check_grid("rest after placement", "0", "false")
        contacts = [(x + 0.5, y + dy, z + 0.5) for x, y, z in floor for dy in (0, 2)]
        p.set_entities(contacts)
        p.step()
        check_grid("simultaneous contact", "1", "true")
        p.step(10)
        check_grid("continuous contact after polling", "1", "true")
        p.set_entities([])
        p.step()
        check_grid("plate departure", "0", "true")
        p.step(9)
        check_grid("wire departure", "0", "false")
        p.set_entities(contacts[-2:])
        p.step()
        x, y, z = floor[-1]
        r.check("re-enter the last pair only", p.part(x, y, z, "power") == "1"
                and p.part(x, y + 2, z, "powered") == "true"
                and p.part(*floor[0], "power") == "0")
        p.put(x, y, z, stone)
        p.set_entities([])
        p.step(10)
        r.check("removed sensor does not overwrite its replacement", p.get(x, y, z) == stone)
    finally:
        p.close()
    print(f"[SUMMARY] contacts: {r.passed}/{r.passed + r.failed} PASS, {r.failed} FAIL")
    return int(r.failed > 0)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--dll", type=Path, required=True)
    parser.add_argument("--region", type=Path, required=True)
    args = parser.parse_args()
    raise SystemExit(run(args.dll, args.region))
