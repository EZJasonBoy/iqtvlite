"""Validate shipped native ABI identity and required JNI symbol names, not just filenames."""
import argparse
import hashlib
import json
import struct
from pathlib import Path
from zipfile import ZipFile

parser = argparse.ArgumentParser()
parser.add_argument('apk')
parser.add_argument('--abi', choices=['armeabi-v7a', 'arm64-v8a'], action='append')
args = parser.parse_args()

path = Path(args.apk)
# Budget raised to 30,000,000 B by explicit user decision 2026-11-20 ("最高30MB、性能与运行速度最高优先").
# This authorizes the zero-copy SurfaceView base (and future FFmpeg MP2) size headroom; it is NOT a
# silent relaxation. Kept: dual-ABI/JNI/keep checks and true-byte reporting below; no ABI/feature removed.
max_bytes = 30000000
assert path.stat().st_size <= max_bytes, f'APK size {path.stat().st_size} exceeds {max_bytes}; report variant/dependency/resource deltas'
required = [b'Java_tv_iqtvlite_app_RustBridge_' + name for name in [b'version', b'parseM3u', b'parseM3uBin', b'stableId', b'parseXmltvFile', b'parseXmltvFileSince', b'parseXmltvFileBin', b'xtreamToM3u']]
report = {'apk': path.name, 'bytes': path.stat().st_size, 'sha256': hashlib.sha256(path.read_bytes()).hexdigest(), 'native': []}
abi_specs = {
    'armeabi-v7a': (1, 40),
    'arm64-v8a': (2, 183),
}
target_abis = args.abi or ['armeabi-v7a', 'arm64-v8a']
with ZipFile(path) as apk:
    dex = b''.join(apk.read(name) for name in apk.namelist() if name.endswith('.dex'))
    for descriptor in [b'Ltv/iqtvlite/app/RustBridge;', b'Ltv/iqtvlite/app/EpgData;', b'Ltv/iqtvlite/app/EpgProgram;', b'Ltv/iqtvlite/app/SplashActivity;']:
        assert descriptor in dex, f'R8 removed/renamed required class {descriptor.decode()}'
    report['required_dex_classes'] = 'present (runtime tests still required)'
    for abi in target_abis:
        elf_class, machine = abi_specs[abi]
        data = apk.read(f'lib/{abi}/libiqtvlite_capi.so')
        assert data[:4] == b'\x7fELF' and data[4] == elf_class, f'Invalid ELF class for {abi}'
        assert struct.unpack_from('<H', data, 18)[0] == machine, f'Wrong machine for {abi}'
        for symbol in required:
            assert symbol + b'\0' in data, f'{abi} missing {symbol.decode()}'
        report['native'].append({'abi': abi, 'bytes': len(data), 'jni_symbols': 'present'})
print(json.dumps(report, indent=2))
