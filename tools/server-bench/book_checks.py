"""Real book editing, plugin vetoes, previews and restart through protocol 774."""
import json
from pathlib import Path
import struct
import functional_probe as fp
from paper_probe_host import arguments, command, compile_plugin, server, stage
from persistent_api_probe import profile
from worldgen_probe import nbt_decode

OWNER = 'Scribe'
DRAFT, WRITTEN = fp.item_id('WRITABLE_BOOK'), fp.item_id('WRITTEN_BOOK')
LITERAL = '{"text":"player","click_event":{"action":"run_command","command":"/stop"}}'


def check(ok, *context):
    if not ok:
        raise AssertionError(context)


def use(bot, seq, hand=0):
    start = len(bot.packets)
    bot.send(0x40, fp.vi(hand) + fp.vi(seq) + struct.pack('>ff', 0., 0.))
    check(bot.wait_packet(lambda p: p[:2] == (4, fp.vi(seq)), start=start, timeout=8), 'use ack', seq, bot.error)
    return start


def edit(slot, pages, title=None):
    return (fp.vi(slot) + fp.vi(len(pages)) + b''.join(map(fp.mcstr, pages)) +
            (b'\0' if title is None else b'\1' + fp.mcstr(title)))


def probe(bot, action, count=None, slot=None):
    prefix = 'BOOK ' + action.split()[0]
    reply = command(bot, '/bookprobe ' + action, prefix)
    if count is not None:
        prefix += f' count={count} slot={slot}'
    check(fp.body_has(reply, prefix) and fp.body_has(reply, 'error=-'), prefix, reply)
    return reply


class Reader:
    def __init__(self, body):
        self.body = body
        self.off = 0

    def vi(self):
        value, self.off = fp.read_vi(self.body, self.off)
        return value

    def text(self):
        n = self.vi()
        self.off += n
        return self.body[self.off-n:self.off].decode()

    def tag(self):
        result, size = nbt_decode(self.body[self.off:], network=True)
        self.off += size
        return result

    def flag(self):
        value = self.vi()
        check(value in (0, 1), 'bad flag')
        return bool(value)

    def filtered(self, read):
        return read(), read() if self.flag() else None

    def item(self):
        count = self.vi()
        if not count:
            return 0, 0, {}
        kind = self.vi()
        components = {}
        size = self.vi()
        check(self.vi() == 0, 'removed component')
        for _ in range(size):
            key = self.vi()
            check(key not in components, 'duplicate key')
            if key == 0:
                components[0] = self.tag()
            elif key == 52:
                components[key] = [self.filtered(self.text) for _ in range(self.vi())]
            elif key == 53:
                title = self.filtered(self.text)
                author, generation = self.text(), self.vi()
                pages = [self.filtered(self.tag) for _ in range(self.vi())]
                components[key] = (title, author, generation, pages, self.flag())
            else:
                raise AssertionError(('unexpected component', key))
        return kind, count, components

    def finish(self):
        check(self.off == len(self.body), 'trailing bytes', self.off, len(self.body))


def read_slot(body):
    r = Reader(body)
    slot, value = r.vi(), r.item()
    r.finish()
    return slot, value


def slots(body):
    r = Reader(body)
    check(r.vi() == 0, 'player inventory')
    r.vi()
    result = [r.item() for _ in range(r.vi())]
    check(r.item() == (0, 0, {}), 'cursor')
    r.finish()
    return result


def expect(bot, start, packet, issue, test=lambda _: True):
    found = bot.wait_packet(lambda p: p[0] == packet and test(p[1]), start=start, timeout=10)
    check(found, issue, bot.error, [hex(p[0]) for p in bot.packets[start:][-20:]])
    return found[1]


def seed(bot):
    start = len(bot.packets)
    probe(bot, 'seed', 0, -1)
    body = expect(bot, start, 0x12, 'seeded inventory',
                  lambda b: b.startswith(b'\0') and b'initial' in b)
    items = slots(body)
    check(items[36][0] == DRAFT and items[45][0] == DRAFT, items)


def send(bot, body, ok_slot=None):
    start = len(bot.packets)
    bot.send(0x17, body)
    if ok_slot is None:
        return slots(expect(bot, start, 0x12, 'missing correction', lambda b: b.startswith(b'\0')))
    return read_slot(expect(bot, start, 0x6a, 'saved slot', lambda b: fp.read_vi(b)[0] == ok_slot))[1]


def vetoes(bot):
    seed(bot)
    for seq, invalid in enumerate([edit(4, ['inactive']), edit(40, ['other']), edit(9, ['bad']),
                                   edit(0, ['A' * 1025]), edit(0, ['x'] * 101),
                                   edit(0, ['x'], 'y' * 33), edit(0, [], '   '),
                                   edit(0, ['x']) + b'\0', b'\0\1\1\xff\0',
                                   b'\0\0\2', b'\0\1\xff\xff\xff\xff\x0f'], 1):
        use(bot, seq)
        items = send(bot, invalid)
        check(items[36][2][52] == [('initial', None)] and items[40][0] == DRAFT, seq)
    probe(bot, 'state', 0, -1)
    for i, mode in enumerate(['deny', 'cancel', 'equal', 'replace']):
        probe(bot, 'mode ' + mode)
        use(bot, 30 + i)
        corrected = send(bot, edit(0, ['content'], 'invalid'))
        probe(bot, 'state', i, 0 if i else -1)
        if mode == 'replace':
            check(corrected[36][:2] == (fp.item_id('APPLE'), 2), 'listener replacement')
        else:
            check(corrected[36][2][52] == [('initial', None)], mode)
    seed(bot)
    probe(bot, 'mode switch')
    use(bot, 36)
    send(bot, edit(0, ['wrong']))
    probe(bot, 'check 0 WRITABLE_BOOK 1 - - initial', 1, 0)
    print('PASS hand, bounds, invalid UTF-8, veto, equal-clone replacement and listener slot changes', flush=True)


def preview(bot, other):
    observer = len(other.packets)
    for action, title, author in [('preview', 'Preview', 'Paper'), ('adventure', 'Story', 'Reader')]:
        start = len(bot.packets)
        probe(bot, action)
        frames = [(pid, data) for pid, data, _ in bot.packets[start:] if pid in (0x38, 0x6a)]
        index = frames.index((0x38, b'\0'))
        check(index > 0 and frames[index - 1][0] == frames[index + 1][0] == 0x6a, 'preview sequence')
        before, after = [read_slot(frames[i][1]) for i in (index - 1, index + 1)]
        check(before[0] == after[0] == 0 and after[1][0] == DRAFT, 'preview restore', after)
        content = before[1][2][53]
        check(content[0][0] == title and content[1] == author, 'preview contents', content)
        if action == 'preview':
            check(content[0][1] == 'Alternative' and content[2] == 1 and content[4]
                  and content[3][0][1]['text'] == 'alternate', 'preview filters', content)
    check(not any(p[0] == 0x38 for p in other.packets[observer:]), 'preview leaked')
    print('PASS Paper and Adventure preview, ordered restore and per-viewer isolation', flush=True)


def write(bot):
    probe(bot, 'mode unsign')
    use(bot, 40)
    draft = send(bot, edit(0, ['editable'], 'CancelledSignature'), 0)
    check(draft[0] == DRAFT and draft[2][52] == [('editable', None)], 'unsign', draft)
    probe(bot, 'mode normal')
    pages = ['first', '中文\n🌍'] + ['页' * 1024] * 98
    use(bot, 41)
    draft = send(bot, edit(0, pages), 0)
    check(draft[2][52] == [(s, None) for s in pages], 'large draft')
    send(bot, edit(0, ['second']))
    probe(bot, 'check 0 WRITABLE_BOOK 100 - - first', 2, 0)
    use(bot, 42)
    signed = send(bot, edit(0, ['first', LITERAL, '下一页'], '  Journal  '), 0)
    check(signed[:2] == (WRITTEN, 1) and signed[2][53] == (('Journal', None), OWNER, 0,
          [({'text': x}, None) for x in ('first', LITERAL, '下一页')], True), 'literal signature', signed)
    probe(bot, 'check 0 WRITTEN_BOOK 3 Journal ' + OWNER + ' first', 3, 0)
    probe(bot, 'mode rewrite')
    use(bot, 43, 1)
    signed = send(bot, edit(40, ['old'], 'Original'), 40)
    check(signed[2][53][0] == ('Listener', None) and signed[2][53][1] == 'Editor', 'listener signing')
    probe(bot, 'check 40 WRITTEN_BOOK 1 Listener Editor aqua', 4, 40)
    print('PASS one-shot saves, 100 x 1024 limit, literal signature, plugin rewrite and offhand', flush=True)


def main():
    args = arguments(__doc__).parse_args()
    out = stage(args, 'book', OWNER)
    compile_plugin(out, Path(__file__).parent / 'book-plugin', 'BookProbe')
    with server(out, args, 'edit', OWNER) as (bot, join):
        fp.wait_initial_sync(bot)
        command(bot, '/gamemode survival ' + OWNER, 'Survival')
        vetoes(bot)
        seed(bot)
        other = join('Reader')
        fp.wait_initial_sync(other)
        preview(bot, other)
        write(bot)
    data = profile(out, OWNER)['Inventory']
    saved = [s['components']['minecraft:written_book_content'] for s in data if s['id'].endswith(':written_book')]
    check(len(saved) == 2 and {s['author'] for s in saved} == {'Editor', OWNER}, 'disk', saved)
    with server(out, args, 'read', OWNER) as (bot, _):
        fp.wait_initial_sync(bot)
        probe(bot, 'check 0 WRITTEN_BOOK 3 Journal ' + OWNER + ' first')
        probe(bot, 'check 40 WRITTEN_BOOK 1 Listener Editor aqua')
        for hand in (0, 1):
            start = use(bot, 60 + hand, hand)
            expect(bot, start, 0x38, 'read hand', lambda b: b == fp.vi(hand))
            send(bot, edit(40 if hand else 0, ['overwrite']))
        probe(bot, 'state', 0, -1)
        print('PASS signed survival restart, both hands readable, signed edits rejected', flush=True)
    (out / 'result.json').write_text(json.dumps(dict(signed=2, vetoes=True, previews=2, restart=True)))


if __name__ == '__main__':
    main()
