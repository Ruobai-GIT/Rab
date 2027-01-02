"""Independently inspect cloud CSV records. Use --self-test for pure Python fixtures."""
from pathlib import Path
import csv
import hashlib
import io
import json
import math
import struct
import sys
import zipfile
import zlib

if not __debug__:
    raise RuntimeError('Motion evidence verification requires Python assertions.')

BASE = Path(__file__).resolve().parent
AXES = ('Left', 'Top', 'Right', 'Bottom')
COLUMNS = ('direction', 'ms', 'browseProgress', 'gridProgress',
    *(prefix + axis for prefix in ('browse', 'grid', 'address', 'overview') for axis in AXES),
    'browseSurfaceAlpha', 'gridSurfaceAlpha', 'browseContentAlpha', 'gridContentAlpha',
    'mergedBrowseHits', 'mergedGridHits')
GRID_COLUMNS = ('gridProgress', 'gridSurfaceAlpha', 'gridContentAlpha',
    *(prefix + axis for prefix in ('grid', 'overview') for axis in AXES))
OTHER_CARD_CSV = 'device-info/motion-overview-other-card.csv'
OTHER_CARD_SAMPLES = (('held', 120), ('before-back', 60), ('before-commit', 180))
OTHER_CARD_PNGS = tuple(f'device-info/motion-40-other-{i:02d}.png' for i in range(4))
HELD_OTHER_CARD_PNG = OTHER_CARD_PNGS[2]


def read(path):
    return json.loads(path.read_text('utf-8-sig'))


def number(row, key):
    assert row[key] is not None and row[key] != '', ('Missing numeric value', key)
    value = float(row[key])
    assert math.isfinite(value), ('Nonfinite numeric value', key, row[key])
    return value


def bounds(row, prefix):
    result = tuple(number(row, prefix + axis) for axis in AXES)
    assert result[2] > result[0] and result[3] > result[1], ('Empty bounds', prefix, result)
    return result


def dimensions(rect):
    left, top, right, bottom = rect
    return ((left + right) / 2, (top + bottom) / 2, right - left, bottom - top)


def aligned(first, second, tolerance):
    # Kotlin checks centers and sizes. Independent edge limits differ under rounding.
    assert all(abs(a - b) <= tolerance for a, b in zip(dimensions(first), dimensions(second))), (
        'Capsule center or size differs', first, second, tolerance)
    return max(abs(a - b) for a, b in zip(first, second))


def validate_frame(row):
    assert set(row) == set(COLUMNS) and all(value is not None for value in row.values())
    assert row['direction'] and number(row, 'ms') >= 0
    progress = number(row, 'browseProgress')
    assert 0 <= progress <= 1
    for key in ('browseSurfaceAlpha', 'browseContentAlpha'):
        assert 0 <= number(row, key) <= 1
    browse, address = bounds(row, 'browse'), bounds(row, 'address')
    moving = 0 < progress < 1
    has_grid = row['gridProgress'] != ''
    if moving:
        assert has_grid and not row['mergedBrowseHits'] and not row['mergedGridHits']
    error = 0.0
    if has_grid:
        grid_progress = number(row, 'gridProgress')
        assert 0 <= grid_progress <= 1 and abs(progress - grid_progress) <= .0001
        for key in ('gridSurfaceAlpha', 'gridContentAlpha'):
            assert 0 <= number(row, key) <= 1
        assert abs(number(row, 'browseSurfaceAlpha') + number(row, 'gridSurfaceAlpha') - 1) <= .001
        assert min(number(row, 'browseContentAlpha'), number(row, 'gridContentAlpha')) <= .001
        error = max(aligned(browse, bounds(row, 'grid'), 2),
                    aligned(address, bounds(row, 'overview'), 2))
    else:
        assert all(row[key] == '' for key in GRID_COLUMNS), 'Partial missing grid layer'
        assert not row['mergedGridHits'], 'Missing grid layer has reachable controls'
    return error


def parse_csv(raw):
    reader = csv.DictReader(io.StringIO(raw.decode('utf8')))
    assert reader.fieldnames == list(COLUMNS), 'Unexpected motion CSV columns'
    rows = list(reader)
    assert rows, 'Empty motion CSV'
    for row in rows:
        validate_frame(row)
    return rows


def validate_chrome(rows, animated):
    errors = [validate_frame(row) for row in rows]
    parked, = [row for row in rows if row['direction'] == 'grid-rest']
    returned, = [row for row in rows if row['direction'] == 'page-rest']
    assert number(parked, 'browseProgress') == 1 and parked['gridProgress'] != ''
    assert not parked['mergedBrowseHits']
    assert {'tabs_done', 'overview_add'} <= set(parked['mergedGridHits'].split('|'))
    assert number(returned, 'browseProgress') == 0 and not returned['mergedGridHits']
    assert {'address_bar', 'tabs_button'} <= set(returned['mergedBrowseHits'].split('|'))
    middle = sum(0 < number(row, 'browseProgress') < 1 for row in rows)
    if animated:
        assert {row['direction'] for row in rows} == {'02-enter', '05-return', 'grid-rest', 'page-rest'}
        for direction, increasing in (('02-enter', True), ('05-return', False)):
            flight = [row for row in rows if row['direction'] == direction]
            assert len(flight) >= 4
            progress = [number(row, 'browseProgress') for row in flight]
            assert sum(0 < value < 1 for value in progress) >= 3
            assert all((b >= a - .001 if increasing else b <= a + .001)
                       for a, b in zip(progress, progress[1:]))
            assert progress[-1] == (1 if increasing else 0)
    else:
        assert middle == 0 and {row['direction'] for row in rows} == {'grid-rest', 'page-rest'}
    return middle, max(errors)


def validate_reversal(rows):
    errors = [validate_frame(row) for row in rows]
    assert {row['direction'] for row in rows} == {'reverse-enter', 'back-delivered', 'back-return'}
    before = [row for row in rows if row['direction'] == 'reverse-enter'][-1]
    back, = [row for row in rows if row['direction'] == 'back-delivered']
    assert .05 < number(before, 'browseProgress') < .95
    assert abs(number(before, 'browseProgress') - number(back, 'browseProgress')) <= .001
    aligned(bounds(before, 'address'), bounds(back, 'address'), 1)
    returned = [row for row in rows if row['direction'] == 'back-return']
    assert len(returned) >= 3 and number(returned[-1], 'browseProgress') == 0
    previous, moving_frames = number(back, 'browseProgress'), 0
    previous_ms = number(back, 'ms')
    for row in returned:
        progress = number(row, 'browseProgress')
        elapsed = number(row, 'ms')
        assert elapsed > previous_ms
        assert abs(progress - previous) < .18
        assert progress - previous <= 5 * (elapsed - previous_ms) / 1000 + .001
        if abs(progress - previous) > .00001:
            moving_frames += 1
        if moving_frames > 1:
            assert progress <= previous + .001
        previous = progress
        previous_ms = elapsed
    return max(errors)


def validate_other_card(rows):
    assert [(row['direction'], number(row, 'ms')) for row in rows] == list(OTHER_CARD_SAMPLES), (
        'Incomplete other-card spread evidence')
    errors = [validate_frame(row) for row in rows]
    for row in rows:
        assert .001 <= number(row, 'browseProgress') <= .999
        assert number(row, 'browseContentAlpha') <= .001, 'Outgoing address visible over other card'
    assert number(rows[0], 'browseSurfaceAlpha') > .70, 'Held preview requires visible outgoing glass'
    return max(errors)


def validate_png(raw, pixel_rows=()):
    assert raw.startswith(bytes((137, 80, 78, 71, 13, 10, 26, 10)))
    offset, header, ended = 8, None, False
    compressed = bytearray()
    while offset < len(raw):
        assert offset + 12 <= len(raw)
        count, kind = struct.unpack_from('>I4s', raw, offset)
        start, end = offset + 8, offset + 8 + count
        assert end + 4 <= len(raw) and zlib.crc32(raw[offset + 4:end]) == struct.unpack_from('>I', raw, end)[0]
        data = raw[start:end]
        assert header is not None or kind == b'IHDR'
        if kind == b'IHDR':
            assert header is None and count == 13
            header = struct.unpack('>IIBBBBB', data)
        elif kind == b'IDAT':
            compressed.extend(data)
        elif kind == b'IEND':
            assert count == 0 and end + 4 == len(raw)
            ended = True
        offset = end + 4
    assert ended and header is not None
    width, height, depth, color, compression, filtering, interlace = header
    assert (width, height) == (1080, 2400), 'Unexpected API 35 window capture dimensions'
    assert depth == 8 and color in (2, 6) and (compression, filtering, interlace) == (0, 0, 0)
    stride = width * (3 if color == 2 else 4) + 1
    decoder = zlib.decompressobj()
    data = decoder.decompress(compressed, stride * height + 1)
    assert decoder.eof and not decoder.unused_data and not decoder.unconsumed_tail
    assert len(data) == stride * height and all(data[y * stride] <= 4 for y in range(height))
    if not pixel_rows:
        return width, height
    selected = set(pixel_rows)
    assert all(type(y) is int and 0 <= y < height for y in selected)
    channels = 3 if color == 2 else 4
    previous, result = bytearray(stride - 1), {}
    # Decode the selected rows directly from the CRC-checked PNG. This keeps the
    # evidence check independent from the Android assertion and image libraries.
    for y in range(max(selected) + 1):
        start = y * stride
        kind = data[start]
        row = bytearray(data[start + 1:start + stride])
        if kind == 1:
            for x in range(channels, len(row)):
                row[x] = (row[x] + row[x - channels]) & 255
        elif kind == 2:
            row = bytearray((value + above) & 255 for value, above in zip(row, previous))
        elif kind in (3, 4):
            for x in range(len(row)):
                left = row[x - channels] if x >= channels else 0
                above = previous[x]
                if kind == 3:
                    predictor = (left + above) // 2
                else:
                    upper_left = previous[x - channels] if x >= channels else 0
                    estimate = left + above - upper_left
                    distances = (abs(estimate - left), abs(estimate - above), abs(estimate - upper_left))
                    predictor = (left, above, upper_left)[distances.index(min(distances))]
                row[x] = (row[x] + predictor) & 255
        previous = row
        if y in selected:
            result[y] = bytes(row)
    return width, height, channels, result


def validate_other_card_pixels(raw, held):
    left, top, right, bottom = bounds(held, 'address')
    x = int((left + right) / 2)
    glass_y = int(top + (bottom - top) * .22)
    page_y = int(top - (bottom - top) * .18)
    width, height, channels, decoded = validate_png(raw, (glass_y, page_y))
    assert 5 <= x < width - 5 and glass_y != page_y
    def patch(y):
        row = decoded[y]
        if channels == 4:
            assert all(row[(x + offset) * channels + 3] == 255 for offset in range(-5, 6)), (
                'Other-card pixel sample is not opaque', y)
        values = [[row[(x + offset) * channels + channel] for offset in range(-5, 6)]
                  for channel in range(3)]
        assert all(max(channel) - min(channel) <= 3 for channel in values), (
            'Other-card pixel sample crosses content or an edge', y)
        return [sum(channel) / len(channel) for channel in values]
    glass, page = patch(glass_y), patch(page_y)
    assert max(abs(value - expected) for value, expected in zip(page, (0x86, 0x54, 0x3a))) <= 8, (
        'Other-card background sample differs from the synthetic document', page)
    differences = [abs(a - b) for a, b in zip(glass, page)]
    assert max(differences) >= 10, ('Other-card glass is visually absent', glass, page)
    return {'x': x, 'glassY': glass_y, 'pageY': page_y, 'glassRgb': glass,
            'backgroundRgb': page, 'absoluteRgbDifference': differences,
            'maxAbsoluteChannelDifference': max(differences)}


def inspect_other_card(archive, capture):
    csv = archive.read(OTHER_CARD_CSV)
    rows = parse_csv(csv)
    other_card = {'rows': len(rows), 'csvSha256': hashlib.sha256(csv).hexdigest(),
        'maxBoundsEdgeErrorPx': validate_other_card(rows),
        'heldBrowseSurfaceAlpha': number(rows[0], 'browseSurfaceAlpha'), 'screenshots': {}}
    if capture:
        assert sorted(item for item in archive.namelist() if item.startswith('device-info/motion-40-other-')
                      and item.endswith('.png')) == list(OTHER_CARD_PNGS)
        for name in OTHER_CARD_PNGS:
            data = archive.read(name)
            width, height = validate_png(data)
            other_card['screenshots'][name] = {'sha256': hashlib.sha256(data).hexdigest(),
                                              'size': len(data), 'width': width, 'height': height}
            if name == HELD_OTHER_CARD_PNG:
                other_card['pixels'] = validate_other_card_pixels(data, rows[0])
        assert len({item['sha256'] for item in other_card['screenshots'].values()}) == len(OTHER_CARD_PNGS)
    return other_card


def validate_binding(run_id, run, acceptance, record):
    assert str(run['id']) == str(acceptance['run']) == run_id
    assert run['status'] == 'completed' and run['conclusion'] == 'success'
    assert run['head_sha'] == acceptance['revision'] and run['head_branch'] == 'feat/safari-ui'
    assert str(record['workflow_run']['id']) == run_id
    assert record['workflow_run']['head_sha'] == run['head_sha']


def inspect(run_id, require_other_card=False):
    assert run_id.isdigit()
    root = BASE / run_id
    run, acceptance = read(root / 'run.json'), read(root / 'acceptance-rab.json')
    records = read(root / 'artifacts.json')
    suites = {}
    for level, suite in acceptance['suites'].items():
        assert type(suite['animation']) is bool
        record, = [entry for entry in records if entry['digest'] == suite['artifact']]
        validate_binding(run_id, run, acceptance, record)
        assert Path(record['name']).name == record['name'] and '/' not in record['name'] and chr(92) not in record['name']
        archive = root / (record['name'] + '.zip')
        assert archive.stat().st_size == record['size_in_bytes']
        with archive.open('rb') as stream:
            assert 'sha256:' + hashlib.file_digest(stream, 'sha256').hexdigest() == record['digest']
        with zipfile.ZipFile(archive) as source:
            raw = source.read('device-info/motion-overview-chrome.csv')
            rows = parse_csv(raw)
            middle, max_error = validate_chrome(rows, suite['animation'])
            reversal = {}
            if suite['animation']:
                reverse_raw = source.read('device-info/motion-overview-reversal.csv')
                reverse = parse_csv(reverse_raw)
                reverse_error = validate_reversal(reverse)
                reversal = {'reversalRows': len(reverse),
                    'reversalCsvSha256': hashlib.sha256(reverse_raw).hexdigest(),
                    'reversalMaxBoundsEdgeErrorPx': reverse_error}
            other_card = {}
            if require_other_card or OTHER_CARD_CSV in source.namelist():
                other_card['otherCard'] = inspect_other_card(source, level == '35')
            suites[level] = {'rows': len(rows), 'intermediateRows': middle,
                'maxBoundsEdgeErrorPx': max_error, 'csvSha256': hashlib.sha256(raw).hexdigest(),
                'animated': suite['animation'], 'artifactDigest': record['digest'], **reversal, **other_card}
    assert set(suites) == {'29', '35', '36'}
    result = {'revision': run['head_sha'], 'run': int(run_id), 'result': 'PASS', 'suites': suites}
    (root / 'overview-chrome-check.json').write_text(json.dumps(result, indent=2) + chr(10), encoding='utf8')
    print(json.dumps(result, indent=2))


def self_test():
    from copy import deepcopy
    checks = 0

    def rejected(action):
        nonlocal checks
        try:
            action()
        except (AssertionError, ValueError, KeyError, TypeError):
            checks += 1
        else:
            raise AssertionError('An invalid synthetic sample was accepted')

    def frame(progress, direction='02-enter'):
        row = dict.fromkeys(COLUMNS, '')
        row.update(direction=direction, ms='0', browseProgress=str(progress),
            browseSurfaceAlpha=str(1 - progress), browseContentAlpha='1' if progress < .3 else '0')
        for prefix in ('browse', 'address'):
            row.update({prefix + axis: str(value) for axis, value in zip(AXES, (0, 0, 100, 40))})
        if progress > 0:
            row.update(gridProgress=str(progress), gridSurfaceAlpha=str(progress),
                       gridContentAlpha='1' if progress > .7 else '0')
            for prefix in ('grid', 'overview'):
                row.update({prefix + axis: str(value) for axis, value in zip(AXES, (0, 0, 100, 40))})
        if progress == 0:
            row['mergedBrowseHits'] = 'address_bar|tabs_button'
        if progress == 1:
            row['mergedGridHits'] = 'tabs_done|overview_add'
        return row

    chrome = [frame(p) for p in (0, .2, .5, .8, 1)]
    chrome += [frame(1, 'grid-rest')]
    chrome += [frame(p, '05-return') for p in (1, .8, .5, .2, 0)]
    chrome += [frame(0, 'page-rest')]
    assert validate_chrome(chrome, True)[0] == 6
    validate_chrome([frame(1, 'grid-rest'), frame(0, 'page-rest')], False)
    checks += 2
    reverse = [frame(.5, 'reverse-enter'), frame(.5, 'back-delivered')]
    reverse += [frame(p, 'back-return') for p in (.5, .51, .36, .2, .07, 0)]
    for index, row in enumerate(reverse[2:], start=1):
        row['ms'] = str(index * 16)
    validate_reversal(reverse)
    checks += 1
    stale = deepcopy(reverse)
    stale[2]['browseProgress'] = stale[2]['gridProgress'] = '.61323858'
    rejected(lambda: validate_reversal(stale))
    duplicate_time = deepcopy(reverse)
    duplicate_time[3]['ms'] = duplicate_time[2]['ms']
    rejected(lambda: validate_reversal(duplicate_time))
    text = io.StringIO()
    writer = csv.DictWriter(text, fieldnames=COLUMNS, lineterminator=chr(10))
    writer.writeheader()
    writer.writerows(chrome)
    assert parse_csv(text.getvalue().encode('utf8')) == chrome
    checks += 1

    for key in ('browseProgress', 'browseSurfaceAlpha', 'browseContentAlpha', 'browseLeft',
                'addressRight', 'gridProgress', 'gridSurfaceAlpha', 'gridContentAlpha', 'overviewBottom'):
        for invalid in ('NaN', 'Infinity', '-Infinity', ''):
            row = frame(.5)
            row[key] = invalid
            rejected(lambda row=row: validate_frame(row))
    for key, value in (('browseRight', '0'), ('addressBottom', '-1'),
                       ('gridProgress', '1.1'), ('browseSurfaceAlpha', '-.1'),
                       ('mergedBrowseHits', 'tabs_button'), ('mergedGridHits', 'tabs_done')):
        row = frame(.5)
        row[key] = value
        rejected(lambda row=row: validate_frame(row))
    missing = frame(.5)
    del missing['browseLeft']
    rejected(lambda: validate_frame(missing))
    partial = frame(0)
    partial['gridLeft'] = '0'
    rejected(lambda: validate_frame(partial))

    rounded = frame(.5)
    for prefix in ('grid', 'overview'):
        rounded.update({prefix + axis: str(value) for axis, value in zip(AXES, (1, 1, 103, 43))})
    assert validate_frame(rounded) == 3
    checks += 1
    rounded['overviewRight'] = '103.01'
    rejected(lambda: validate_frame(rounded))
    jumped = deepcopy(reverse)
    for prefix in ('address', 'overview'):
        for axis in ('Left', 'Right'):
            jumped[1][prefix + axis] = str(float(jumped[1][prefix + axis]) + 1.1)
    # Each row is aligned, but the Back delivery must stay within one pixel.
    rejected(lambda: validate_reversal(jumped))
    nan_reverse = deepcopy(reverse)
    nan_reverse[3]['addressTop'] = 'NaN'
    rejected(lambda: validate_reversal(nan_reverse))
    # Explicitly remove a measured middle frame, keeping the other direction intact.
    short = [row for row in chrome if not (row['direction'] == '02-enter' and row['browseProgress'] == '0.2')]
    rejected(lambda: validate_chrome(short, True))
    bad_rest = deepcopy(chrome)
    next(row for row in bad_rest if row['direction'] == 'grid-rest')['mergedGridHits'] = ''
    rejected(lambda: validate_chrome(bad_rest, True))
    other_card = [frame(.15, name) for name, _ in OTHER_CARD_SAMPLES]
    for row, (_, elapsed) in zip(other_card, OTHER_CARD_SAMPLES):
        row['ms'] = str(elapsed)
        row['browseContentAlpha'] = '0'
    assert validate_other_card(other_card) == 0
    checks += 1
    rejected(lambda: validate_other_card(other_card[:-1]))
    rejected(lambda: validate_other_card(other_card[::-1]))
    for index in range(3):
        changed = deepcopy(other_card)
        changed[index]['ms'] = str(1 + OTHER_CARD_SAMPLES[index][1])
        rejected(lambda changed=changed: validate_other_card(changed))
    for key, value in (('browseContentAlpha', '.2'), ('browseSurfaceAlpha', '.69'),
                       ('gridProgress', '.2'), ('mergedBrowseHits', 'address_bar')):
        changed = deepcopy(other_card)
        changed[0][key] = value
        rejected(lambda changed=changed: validate_other_card(changed))
    def png_chunk(kind, data):
        return struct.pack('>I', len(data)) + kind + data + struct.pack('>I', zlib.crc32(kind + data))
    png = bytes((137, 80, 78, 71, 13, 10, 26, 10))
    png += png_chunk(b'IHDR', struct.pack('>IIBBBBB', 1080, 2400, 8, 6, 0, 0, 0))
    png += png_chunk(b'IDAT', zlib.compress(bytes(2400 * (1080 * 4 + 1))))
    png += png_chunk(b'IEND', b'')
    assert validate_png(png) == (1080, 2400)
    checks += 1
    rejected(lambda: validate_png(png[:-1]))
    rejected(lambda: validate_png(png + b'x'))

    def capture_png(scanlines, color=2):
        result = bytes((137, 80, 78, 71, 13, 10, 26, 10))
        result += png_chunk(b'IHDR', struct.pack('>IIBBBBB', 1080, 2400, 8, color, 0, 0, 0))
        result += png_chunk(b'IDAT', zlib.compress(scanlines))
        return result + png_chunk(b'IEND', b'')

    # Exercise every PNG unfilter path before relying on a decoded screenshot.
    for channels in (3, 4):
        source_rows = [bytes((x * 7 + y * 19) % 256 for x in range(1080 * channels)) for y in range(5)]
        filtered = []
        previous = bytes(1080 * channels)
        for kind, row in enumerate(source_rows):
            encoded = bytearray()
            for x, value in enumerate(row):
                left = row[x - channels] if x >= channels else 0
                above = previous[x]
                upper_left = previous[x - channels] if x >= channels else 0
                estimate = left + above - upper_left
                distances = (abs(estimate - left), abs(estimate - above), abs(estimate - upper_left))
                predictor = (0, left, above, (left + above) // 2,
                             (left, above, upper_left)[distances.index(min(distances))])[kind]
                encoded.append((value - predictor) & 255)
            filtered.append(bytes((kind,)) + encoded)
            previous = row
        filtered.extend([bytes(1 + 1080 * channels)] * (2400 - len(filtered)))
        pixels = capture_png(b''.join(filtered), color=2 if channels == 3 else 6)
        width, height, decoded_channels, decoded = validate_png(pixels, tuple(range(5)))
        assert (width, height, decoded_channels) == (1080, 2400, channels)
        assert all(decoded[y] == expected for y, expected in enumerate(source_rows))
        checks += 1

    held = deepcopy(other_card[0])
    held.update({prefix + axis: str(value) for prefix in ('address', 'overview')
                 for axis, value in zip(AXES, (100, 2200, 980, 2300))})
    def pixel_fixture(glass, background=(0x86, 0x54, 0x3a), noisy=False):
        background_row = bytes(background) * 1080
        rows = [b'\0' + background_row] * 2400
        glass_row = bytearray(background_row)
        glass_row[535 * 3:546 * 3] = bytes(glass) * 11
        if noisy:
            glass_row[540 * 3] = (glass_row[540 * 3] + 20) % 256
        rows[2222] = b'\0' + glass_row
        return capture_png(b''.join(rows))
    for glass in ((180, 130, 104), (90, 40, 14)):
        metrics = validate_other_card_pixels(pixel_fixture(glass), held)
        assert metrics['maxAbsoluteChannelDifference'] == (46 if glass[0] == 180 else 44)
        checks += 1
    rejected(lambda: validate_other_card_pixels(pixel_fixture((0x86, 0x54, 0x3a)), held))
    rejected(lambda: validate_other_card_pixels(pixel_fixture((180, 130, 104), noisy=True), held))
    rejected(lambda: validate_other_card_pixels(pixel_fixture((180, 130, 104), background=(110, 110, 110)), held))
    offscreen = deepcopy(held)
    offscreen.update(addressLeft='-99', addressRight='99')
    rejected(lambda: validate_other_card_pixels(pixel_fixture((180, 130, 104)), offscreen))

    run = {'id': 123, 'status': 'completed', 'conclusion': 'success',
           'head_sha': 'a' * 40, 'head_branch': 'feat/safari-ui'}
    acceptance = {'run': 123, 'revision': 'a' * 40}
    record = {'workflow_run': {'id': 123, 'head_sha': 'a' * 40}}
    validate_binding('123', run, acceptance, record)
    checks += 1
    for key, value in (('id', 124), ('head_sha', 'b' * 40)):
        other = deepcopy(record)
        other['workflow_run'][key] = value
        rejected(lambda other=other: validate_binding('123', run, acceptance, other))
    rejected(lambda: validate_binding('124', run, acceptance, record))
    print('Synthetic motion CSV checks PASS', checks)


if __name__ == '__main__':
    if sys.argv[1:] == ['--self-test']:
        self_test()
    else:
        run_ids = [arg for arg in sys.argv[1:] if arg != '--require-other-card']
        assert run_ids, 'Provide workflow run IDs or --self-test'
        for run_id in run_ids:
            inspect(run_id, require_other_card='--require-other-card' in sys.argv[1:])
