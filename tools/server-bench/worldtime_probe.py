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
import gzip
from pathlib import Path
import struct
import tempfile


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
    init_file = bind('mc_worldtime_init_from_file', C.c_int, [p, C.c_char_p, p, C.c_size_t])
    apply_weather = bind('mc_worldtime_apply_weather', C.c_int,
                         [p, C.c_int32, C.c_int64, C.c_int64, C.c_int64])
    tick = bind('mc_worldtime_tick', None, [p])
    tick_n = bind('mc_worldtime_tick_n', None, [p, C.c_int64])
    approval = C.CFUNCTYPE(C.c_int, p, C.c_int32)
    guarded = bind('mc_worldtime_tick_guarded', None, [p, approval, p])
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

    def state():
        return (raining(wt), thundering(wt), clear_time(wt), rain_time(wt), thunder_time(wt))

    ck('publish both flags and distinct delays', apply_weather(wt, 3, 0, 27, 11) == 1
       and state() == (1, 1, 0, 27, 11), state())
    for change in ((2, 0, 1, 1), (1, 2, 3, 4), (0, -1, 5, 6), (3, 0, -5, 9),
                   (0, 8, 10, -1), (3, 0, 2**31, 50), (0, 0, 1, 2**31), (0, 2**31, 1, 1)):
        before = state()
        ck(f'invalid {change} leaves weather untouched',
           apply_weather(wt, *change) == 0 and before == state(), state())
    ck('null weather publish rejected', apply_weather(None, 0, 0, 0, 0) == 0)

    # A saved world can be dry but still have delays set explicitly by a plugin.
    # Use the public parser to avoid depending on private C struct layout.
    with tempfile.TemporaryDirectory(prefix='worldtime-') as tmp:
        path = Path(tmp) / 'level.dat'
        for clear in (0, 768):
            nbt = bytearray(b'\x0a\x00\x00\x0a\x00\x04Data')
            for key, value in ((b'clearWeatherTime', clear), (b'rainTime', 391), (b'thunderTime', 124)):
                nbt.extend(b'\x03' + struct.pack('>H', len(key)) + key + struct.pack('>i', value))
            nbt.extend(b'\x00\x00')
            path.write_bytes(gzip.compress(nbt))
            error = C.create_string_buffer(256)
            rc = init_file(wt, str(path).encode('utf8'), error, len(error))
            ck(f'dry save parsed clear={clear}', rc == 0, error.value)
            ck(f'dry timers restored clear={clear}', state() == (0, 0, clear, 391, 124), state())
            set_cycle(wt, 0)
            tick_n(wt, 50)
            ck(f'dry timers remain frozen clear={clear}', state() == (0, 0, clear, 391, 124), state())

    events = []
    policy = 'cancel'

    @approval
    def gate(context, flags):
        events.append((state(), flags))
        if policy == 'retime':
            apply_weather(wt, 1, 0, 129, 55)
        if policy == 'freeze':
            set_cycle(wt, 0)
        return int(policy != 'cancel')

    init(wt, None)
    cmd_weather(wt, 1, 2)
    guarded(wt, gate, None)
    ck('no call before rain changes', not events and state() == (1, 0, 0, 1, 1), events)
    guarded(wt, gate, None)
    ck('gate sees old weather and projected flags', events == [((1, 0, 0, 1, 1), 0)], events)
    ck('veto reschedules rain and thunder clocks', state() == (1, 0, 0, 12000, 168000), state())
    for _ in range(10):
        guarded(wt, gate, None)
    ck('veto does not fire every tick', len(events) == 1 and state() == (1, 0, 0, 11990, 167990), state())

    events.clear()
    apply_weather(wt, 3, 0, 8, 1)
    guarded(wt, gate, None)
    ck('thunder veto leaves rain countdown active', state() == (1, 1, 0, 7, 12000)
       and events == [((1, 1, 0, 8, 1), 1)], (events, state()))

    policy = 'accept'
    apply_weather(wt, 3, 0, 8, 1)
    guarded(wt, gate, None)
    ck('thunder accepted', state() == (1, 0, 0, 7, 168000), state())
    events.clear()
    apply_weather(wt, 0, 0, 1, 1)
    guarded(wt, gate, None)
    ck('simultaneous start is one proposal', state() == (1, 1, 0, 12000, 12000)
       and events == [((0, 0, 0, 1, 1), 3)], (events, state()))

    policy = 'retime'
    apply_weather(wt, 1, 0, 1, 2)
    guarded(wt, gate, None)
    ck('listener retime supersedes proposal', state() == (1, 0, 0, 129, 55), state())
    events.clear()
    policy = 'freeze'
    apply_weather(wt, 1, 0, 1, 2)
    guarded(wt, gate, None)
    guarded(wt, gate, None)
    ck('listener freeze supersedes proposal and suppresses callbacks', state() == (1, 0, 0, 1, 2)
       and len(events) == 1 and get_cycle(wt) == 0, (events, state()))

    passed = sum(1 for _, ok, _ in checks if ok)
    for name, ok, detail in checks:
        print(('PASS ' if ok else 'FAIL ') + name + ('' if ok else ' :: %r' % (detail,)))
    print('[worldtime] RESULT %s (%d/%d checks)'
          % ('PASS' if passed == len(checks) else 'FAIL', passed, len(checks)))
    return 0 if passed == len(checks) else 1


if __name__ == '__main__':
    raise SystemExit(main())
