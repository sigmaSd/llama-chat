#!/usr/bin/env python3
"""Sign an unsigned release APK (the one F-Droid's build server makes) with the app key; prints no secrets."""
import argparse
import json
import os
from pathlib import Path
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('unsigned', type=Path)
parser.add_argument('output', type=Path)
parser.add_argument('--sdk', type=Path, required=True, help='Android SDK (for build-tools/*/apksigner)')
parser.add_argument('--signing', type=Path, default=Path.home()/'.local/share/llama-chat/signing')
args = parser.parse_args()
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
