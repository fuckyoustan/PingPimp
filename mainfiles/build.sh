#!/bin/sh
set -eu
python="${PYTHON:-python3}"
"$python" -V >/dev/null 2>&1 || python=python
"$python" - "$(dirname "$0")" "${1:-manager/app/build/outputs/apk/release/app-release.apk}" "${2:-.}" <<'PY'
import hashlib
import pathlib
import sys
import zipfile

module, apk, out = map(pathlib.Path, sys.argv[1:])
prop = dict(line.split('=', 1) for line in (module/'module.prop').read_text().splitlines())
binary = (module/'system/bin/PingPimp').read_bytes()
if binary[:6] != b'\x7fELF\x02\x01' or binary[16:20] != b'\x03\x00\xb7\x00':
    sys.exit('Expected an AArch64 PIE executable')
with zipfile.ZipFile(apk) as source:
    libs = [name for name in source.namelist() if name.startswith('lib/') and name.endswith('.so')]
    if 'lib/arm64-v8a/libnetmerge.so' not in libs or any(not n.startswith('lib/arm64-v8a/') or n.endswith('/libpingtweak.so') for n in libs):
        sys.exit('Expected an ARM64 manager with Merge and no tweak engine')
manager = apk.read_bytes()
out.mkdir(parents=True, exist_ok=True)
dest = out / ('PingPimp-' + prop['version'] + '.zip')
with zipfile.ZipFile(dest, 'w', zipfile.ZIP_DEFLATED) as package:
    def add(name, data, mode=0o644):
        entry = zipfile.ZipInfo(name)
        entry.create_system = 3
        entry.external_attr = (0o100000 | mode) << 16
        package.writestr(entry, data, compress_type=zipfile.ZIP_DEFLATED)
    for name in ['module.prop', 'customize.sh', 'action.sh', 'post-fs-data.sh', 'service.sh', 'uninstall.sh', 'restore.sh', 'sepolicy.rule']:
        add(name, (module/name).read_bytes().replace(b'\r\n', b'\n'), 0o755 if name.endswith('.sh') else 0o644)
    add('system/bin/PingPimp', binary, 0o755)
    add('PingPimp.apk', manager)
    for name, data in [('apk', manager), ('binary', binary)]:
        add(name+'.sha256', (hashlib.sha256(data).hexdigest() + '\n').encode())
print(dest)
PY
