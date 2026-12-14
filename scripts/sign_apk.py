#!/usr/bin/env python3
"""Sign an unsigned release APK (the one F-Droid's build server makes) with the app key; prints no secrets."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import zipfile

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('unsigned', type=Path)
parser.add_argument('output', type=Path)
parser.add_argument('--sdk', type=Path, required=True, help='Android SDK (for build-tools/*/apksigner)')
parser.add_argument('--signing', type=Path, default=Path.home()/'dev/sign-keys/llama-chat')
args = parser.parse_args()

# The build records the commit it was made from. F-Droid's checkout always finds it, so an APK that says git
# wasn't found won't match F-Droid's build: after `git gc` packs refs/heads/*, the Android plugin no longer
# finds the branch. `git rev-parse HEAD`, then write that into .git/refs/heads/<branch>, and build again.
with zipfile.ZipFile(args.unsigned) as apk:
    vcs = apk.read('META-INF/version-control-info.textproto').decode() if 'META-INF/version-control-info.textproto' in apk.namelist() else ''
if 'revision:' not in vcs:
    sys.exit(f'{args.unsigned} records no git commit ({vcs.strip() or "no version-control info"}), so it won\'t match '
             'F-Droid\'s build. If .git/refs/heads/ has no file for the branch, write the commit there '
             '(git rev-parse HEAD > a temporary file, then move it in place) and build again.')
key = json.loads((args.signing/'credentials.json').read_text())['app']
apksigner = sorted((args.sdk/'build-tools').glob('*/apksigner'), key=lambda p: [int(x) for x in p.parent.name.split('.') if x.isdigit()])[-1]
environment = {**os.environ, 'LLAMA_CHAT_STORE_PASSWORD': key['password'], 'LLAMA_CHAT_KEY_PASSWORD': key['password']}
# Alignment preserved: re-aligning would change the bytes F-Droid compares against its own build.
subprocess.run([str(apksigner), 'sign', '--ks', key['keystore'], '--ks-key-alias', key['alias'],
                '--ks-pass', 'env:LLAMA_CHAT_STORE_PASSWORD', '--key-pass', 'env:LLAMA_CHAT_KEY_PASSWORD',
                '--alignment-preserved', 'true', '--v1-signing-enabled', 'false', '--v2-signing-enabled', 'true',
                '--v3-signing-enabled', 'true', '--v4-signing-enabled', 'false',
                '--out', str(args.output), str(args.unsigned)], env=environment, check=True)
subprocess.run([str(apksigner), 'verify', '--print-certs', str(args.output)], check=True)
