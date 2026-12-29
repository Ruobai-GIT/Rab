#!/usr/bin/env python3
"""Filter a CI-built universal APK before zipalign and re-signing with its original key."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import zipfile


def filter_apk(source, target, abi):
    assert Path(source).resolve() != Path(target).resolve()
    with zipfile.ZipFile(source) as before, zipfile.ZipFile(target, 'w') as after:
        libs = [n for n in before.namelist() if n.startswith('lib/')]
        assert any(n.startswith('lib/' + abi + '/') for n in libs)
        for entry in before.infolist():
            name = entry.filename
            if name.startswith('lib/') and not name.startswith('lib/' + abi + '/'):
                continue
            if re.fullmatch(r'META-INF/[^/]+.(?:SF|RSA|DSA|EC)', name, re.I) or name == 'META-INF/MANIFEST.MF':
                continue
            # Drop old alignment padding. zipalign supplies new page-aligned headers.
            entry.extra = b''
            after.writestr(entry, before.read(name))
    return verify_apk(source, target, abi)


def verify_apk(source, target, abi):
    with zipfile.ZipFile(source) as before, zipfile.ZipFile(target) as after:
        native = [n for n in after.namelist() if n.startswith('lib/') and n.endswith('.so')]
        assert native and {n.split('/')[1] for n in native} == {abi}
        expected = {n for n in before.namelist() if n.startswith('lib/' + abi + '/') and n.endswith('.so')}
        assert set(native) == expected
        checked = []
        for name in before.namelist():
            if name.startswith(('classes', 'res/', 'assets/', 'lib/' + abi + '/')) or name in ('AndroidManifest.xml', 'resources.arsc'):
                assert before.read(name) == after.read(name), name
                checked.append(name)
        assert checked and 'AndroidManifest.xml' in checked
    return dict(abi=abi, universal_bytes=Path(source).stat().st_size, apk_bytes=Path(target).stat().st_size,
                preserved_entries=len(checked), sha256=hashlib.sha256(Path(target).read_bytes()).hexdigest())


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('source')
    parser.add_argument('target')
    parser.add_argument('--abi', required=True, choices=['arm64-v8a', 'x86_64'])
    parser.add_argument('--verify-only', action='store_true')
    args = parser.parse_args()
    print(json.dumps((verify_apk if args.verify_only else filter_apk)(args.source, args.target, args.abi), indent=2))
