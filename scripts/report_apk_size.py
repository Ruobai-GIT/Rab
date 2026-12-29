#!/usr/bin/env python3
"""Report real ZIP payload sizes. Keep native libraries uncompressed and page aligned."""
import collections
import json
from pathlib import Path
import sys
import zipfile

report = {'baseline': {'version': '0.2.85', 'bytes': 26795608}, 'apks': []}
for filename in sys.argv[1:]:
    path = Path(filename)
    groups = collections.Counter()
    with zipfile.ZipFile(path) as apk:
        dex = [entry for entry in apk.infolist() if entry.filename.endswith('.dex')]
        assert dex and all(e.compress_type == zipfile.ZIP_DEFLATED for e in dex)
        for entry in apk.infolist():
            groups[entry.filename.split('/')[0] if not entry.filename.endswith('.dex') else 'dex'] += entry.compress_size
    size = path.stat().st_size
    assert size < report['baseline']['bytes'], 'APK download grew beyond 0.2.85 baseline'
    report['apks'].append(dict(file=path.name, bytes=size, reduction_percent=round(100*(1-size/26795608), 2),
                               zip_payload_bytes=dict(groups)))
assert report['apks'] and report['apks'][-1]['bytes'] < report['apks'][0]['bytes']
print(json.dumps(report, indent=2))
