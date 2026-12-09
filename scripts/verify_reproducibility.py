#!/usr/bin/env -S uv run --script
# /// script
# dependencies = ["apksigcopier"]
# ///
"""Check that an unsigned APK built from source, plus the signature copied from the signed release, gives the
release byte for byte (what F-Droid checks)."""
import argparse
import hashlib
from pathlib import Path
import subprocess
import tempfile

import apksigcopier

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('signed', type=Path)
parser.add_argument('unsigned', type=Path)
parser.add_argument('--apksigner', type=Path, required=True)
args = parser.parse_args()
with tempfile.TemporaryDirectory(dir=args.signed.parent, prefix='repro-check-') as directory:
    copied = Path(directory)/'reproduced.apk'
    apksigcopier.do_copy(str(args.signed), str(args.unsigned), str(copied))
    subprocess.run([str(args.apksigner), 'verify', str(copied)], check=True)
    digest = lambda p: hashlib.file_digest(p.open('rb'), 'sha256').digest()
    if digest(copied) != digest(args.signed):
        raise SystemExit('FAIL: the signed APK differs from the source build with its signature copied')
print('PASS: source build + copied signature is byte-identical to the signed APK, and verifies')
