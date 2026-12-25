#!/bin/sh
set -eu
python="${PYTHON:-python3}"
"$python" -V >/dev/null 2>&1 || python=python
"$python" - "$(dirname "$0")" "${1:-app/build/outputs/apk/release/app-release.apk}" "${2:-.}" <<'PY'
import hashlib
import pathlib
import sys
import zipfile

module, apk, out = map(pathlib.Path, sys.argv[1:])
prop = dict(line.split('=', 1) for line in (module/'module.prop').read_text().splitlines())
with zipfile.ZipFile(apk) as source:
    binary = source.read('lib/arm64-v8a/libpingtweak.so')
    if binary[:5] != b'\x7fELF\x02' or binary[18:20] != b'\xb7\x00':
        sys.exit('Expected an AArch64 ELF binary')
out.mkdir(parents=True, exist_ok=True)
dest = out / ('pingtweakd-' + prop['version'] + '.zip')
with zipfile.ZipFile(dest, 'w', zipfile.ZIP_DEFLATED) as package:
    for name in ['module.prop', 'customize.sh', 'post-fs-data.sh', 'service.sh', 'uninstall.sh', 'restore.sh', 'sepolicy.rule']:
        package.writestr(name, (module/name).read_bytes().replace(b'\r\n', b'\n'))
    package.writestr('pingtweakd', binary)
    package.writestr('apk.sha256', hashlib.sha256(apk.read_bytes()).hexdigest() + '\n')
print(dest)
PY
