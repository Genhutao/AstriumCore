#!/usr/bin/env python3
"""doWeatherCycle worldtime checks against the real bridge DLL (ctypes, no host).

Covers the native weather state machine contract added in round 127:
- fresh state: weather_cycle=1 / weather_known=0 stays clear over ticks;
- cycle on: rain_time / thunder_time count down and toggle naturally;
- cycle off (doWeatherCycle=false): rain/thunder/clear countdowns freeze, weather persists;
- cycle on again: frozen timers resume from their remaining value and expire normally;
- /weather command modes + clear_weather reset; null-pointer safety.

Run: python -B -X utf8 tools/server-bench/worldtime_probe.py --dll <mcchajian_bridge.dll>
"""
from __future__ import annotations

import argparse
import ctypes as C
from pathlib import Path


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument('--dll', default='build/native/msvc-x64-rel/mcchajian_bridge.dll')
    args = ap.parse_args()
    lib = C.CDLL(str(Path(args.dll).resolve()))

    def bind(name, restype, argtypes):
        fn = getattr(lib, name)
        fn.restype = restype
        fn.argtypes = argtypes
        return fn

    p = C.c_void_p
    init = bind('mc_worldtime_init', None, [p, p])
    tick = bind('mc_worldtime_tick', None, [p])
    tick_n = bind('mc_worldtime_tick_n', None, [p, C.c_int64])
    set_weather = bind('mc_worldtime_set_weather', None,
                       [p, C.c_int, C.c_int, C.c_int64, C.c_int64])
    clear_weather = bind('mc_worldtime_clear_weather', None, [p])
    cmd_weather = bind('mc_worldtime_command_weather', None, [p, C.c_int32, C.c_int32])
    set_cycle = bind('mc_worldtime_set_weather_cycle', None, [p, C.c_int])
    get_cycle = bind('mc_worldtime_weather_cycle', C.c_int32, [p])
    raining = bind('mc_worldtime_raining', C.c_int32, [p])
    thundering = bind('mc_worldtime_thundering', C.c_int32, [p])
    known = bind('mc_worldtime_weather_known', C.c_int32, [p])
    rain_time = bind('mc_worldtime_rain_time', C.c_int64, [p])
    thunder_time = bind('mc_worldtime_thunder_time', C.c_int64, [p])
    clear_time = bind('mc_worldtime_clear_weather_time', C.c_int64, [p])
    ticks = bind('mc_worldtime_ticks', C.c_int64, [p])
    set_day = bind('mc_worldtime_set_daylight_cycle', None, [p, C.c_int])
    get_day = bind('mc_worldtime_daylight_cycle', C.c_int32, [p])

    checks: list[tuple[str, bool, object]] = []

    def ck(name: str, ok: bool, detail='') -> None:
        checks.append((name, bool(ok), detail))

    buf = C.create_string_buffer(256)
    wt = C.cast(buf, p)
    init(wt, None)
    ck('init default weather_cycle=1', get_cycle(wt) == 1, get_cycle(wt))
    ck('init weather_known=0 (no fabricated weather)', known(wt) == 0)
    tick_n(wt, 20)
    ck('unknown weather stays clear', raining(wt) == 0 and thundering(wt) == 0 and known(wt) == 0)
    ck('default daylight cycle still 1', get_day(wt) == 1)

    set_weather(wt, 1, 0, 5, 0)
    ck('set_weather rain_time=5', raining(wt) == 1 and rain_time(wt) == 5 and thunder_time(wt) == 0)
    tick_n(wt, 2)
    ck('cycle on: rain_time decrements 5->3', rain_time(wt) == 3 and raining(wt) == 1,
       (rain_time(wt), raining(wt)))

    set_cycle(wt, 0)
    ck('set weather_cycle=0', get_cycle(wt) == 0)
    tick_n(wt, 10)
    ck('cycle off: rain timer frozen (rain_time=3, still raining)',
       rain_time(wt) == 3 and raining(wt) == 1, (rain_time(wt), raining(wt)))
    ck('cycle off: tick counter still advances (gameTime keeps flowing)', ticks(wt) > 0,
       ticks(wt))

    set_cycle(wt, 1)
    ck('set weather_cycle=1', get_cycle(wt) == 1)
    tick_n(wt, 3)
    ck('cycle on resumes: rain clears at 0 (next rain delay scheduled)',
       raining(wt) == 0 and rain_time(wt) > 0 and thunder_time(wt) == 0,
       (raining(wt), rain_time(wt), thunder_time(wt)))

    set_weather(wt, 1, 1, 6, 3)
    ck('thunder start (raining=1 thundering=1 thunder_time=3)',
       raining(wt) == 1 and thundering(wt) == 1 and thunder_time(wt) == 3)
    set_cycle(wt, 0)
    tick_n(wt, 8)
    ck('cycle off freezes thunder/rain timers (3/6, thundering)',
       thundering(wt) == 1 and thunder_time(wt) == 3 and rain_time(wt) == 6,
       (thundering(wt), thunder_time(wt), rain_time(wt)))
    set_cycle(wt, 1)
    tick_n(wt, 3)
    ck('cycle on resumes: thunder toggles off at 0 (next thunder delay scheduled)',
       thundering(wt) == 0 and thunder_time(wt) > 0 and raining(wt) == 1,
       (thundering(wt), thunder_time(wt), raining(wt)))
    tick_n(wt, 3)
    ck('cycle on resumes: rain clears later (thunder timer reset by clear)',
       raining(wt) == 0 and rain_time(wt) > 0 and thunder_time(wt) == 0,
       (raining(wt), rain_time(wt), thunder_time(wt)))

    cmd_weather(wt, 0, 20)
    ck('command clear 20t: clear_weather_time=20 & clear',
       clear_time(wt) == 20 and raining(wt) == 0, (clear_time(wt), raining(wt)))
    set_cycle(wt, 0)
    tick_n(wt, 10)
    ck('cycle off freezes clear_weather_time at 20', clear_time(wt) == 20, clear_time(wt))
    set_cycle(wt, 1)
    tick_n(wt, 20)
    ck('cycle on drains clear_weather_time to 0', clear_time(wt) == 0, clear_time(wt))

    cmd_weather(wt, 1, 4)
    ck('command rain 4t', raining(wt) == 1 and rain_time(wt) == 4, (raining(wt), rain_time(wt)))
    set_cycle(wt, 0)
    tick_n(wt, 10)
    ck('cycle off: /weather rain 4t frozen', raining(wt) == 1 and rain_time(wt) == 4,
       (raining(wt), rain_time(wt)))
    set_cycle(wt, 1)
    tick_n(wt, 4)
    ck('cycle on: /weather rain 4t expires (next rain delay scheduled)',
       raining(wt) == 0 and rain_time(wt) > 0, (raining(wt), rain_time(wt)))

    clear_weather(wt)
    ck('clear_weather resets raining/rain_time/clear_weather_time',
       raining(wt) == 0 and rain_time(wt) == 0 and clear_time(wt) == 0)
    set_day(wt, 0)
    ck('daylight cycle setter still independent', get_day(wt) == 0)
    tick(None)
    set_cycle(None, 0)
    init(None, None)
    ck('null pointer safety', get_cycle(None) == 0 and get_day(None) == 0)

    passed = sum(1 for _, ok, _ in checks if ok)
    for name, ok, detail in checks:
        print(('PASS ' if ok else 'FAIL ') + name + ('' if ok else ' :: %r' % (detail,)))
    print('[worldtime] RESULT %s (%d/%d checks)'
          % ('PASS' if passed == len(checks) else 'FAIL', passed, len(checks)))
    return 0 if passed == len(checks) else 1


if __name__ == '__main__':
    raise SystemExit(main())
