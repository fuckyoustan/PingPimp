"""Offline build/release regressions. Run with Python 3 and Bash on PATH.

PINGPIMP_TEST_BASH can point to Git for Windows' usr/bin/sh.exe (GNU Bash).
All native tools and Telegram calls are replaced inside temporary fixtures.
"""
import os
import hashlib
import sys
import zipfile
from html.parser import HTMLParser
from pathlib import Path
import shutil
import subprocess
import tempfile
import textwrap
import unittest


ROOT = Path(__file__).resolve().parents[2]
BASH = os.environ.get("PINGPIMP_TEST_BASH") or shutil.which("bash")


def workflow_step(name):
    lines = (ROOT / ".github/workflows/build.yml").read_text().splitlines()
    start = lines.index("      - name: " + name) + 1
    end = next((i for i in range(start, len(lines))
                if lines[i].startswith("      - ")), len(lines))
    run = next(i for i in range(start, end) if lines[i] == "        run: |")
    return textwrap.dedent("\n".join(lines[run + 1:end])) + "\n"


@unittest.skipUnless(BASH, "Bash is required")
class ReleaseTests(unittest.TestCase):
    def setUp(self):
        approved_temp = Path(os.environ.get("LOCALAPPDATA", "")) / "Temp/opencode"
        self.temp = tempfile.TemporaryDirectory(prefix="pingpimp-release-",
                                              dir=approved_temp if approved_temp.is_dir() else None)
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.env = os.environ.copy()
        self.env["PATH"] = str(Path(BASH).parent) + os.pathsep + self.env["PATH"]

    def write(self, path, data):
        dest = self.root / path
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_text(data, newline="\n")
        dest.chmod(0o755)
        return dest

    def test_standalone_layout_preserves_site_and_remote_manager(self):
        self.assertTrue((ROOT / "manager/app/build.gradle.kts").is_file())
        self.assertTrue((ROOT / "archdaemon/Cargo.toml").is_file())
        self.assertTrue((ROOT / "mainfiles/module.prop").is_file())
        self.assertFalse((ROOT / "app").exists())
        self.assertFalse((ROOT / "rust/pingtweak").exists())
        self.assertFalse((ROOT / "manager/app/src/main/java/org/pingpimp/root").exists())

        manifest = (ROOT / "manager/app/src/main/AndroidManifest.xml").read_text()
        self.assertIn("MergeVpnService", manifest)
        self.assertNotIn("TweakService", manifest)

        site = (ROOT / "site/package.json").read_text()
        self.assertIn('"framer-motion"', site)
        self.assertIn('"test:browser"', site)

    def test_site_checks_run_before_pages_upload(self):
        workflow = (ROOT / '.github/workflows/site.yml').read_text()
        checks = workflow.split('uses: actions/upload-pages-artifact')[0]
        for command in ['npm ci', 'npm test', 'npm run test:browser']:
            self.assertIn(command, checks.split('uses: actions/setup-node')[-1], command)

    def run_shell(self, script, **env):
        path = self.write("case.sh", script)
        return subprocess.run([BASH, "-e", "-o", "pipefail", path.name],
                              cwd=self.root, env={**self.env, **env},
                              text=True, capture_output=True, timeout=30)

    def test_module_manager_and_daemon_versions_match(self):
        prop = dict(line.split('=', 1) for line in (ROOT/'mainfiles/module.prop').read_text().splitlines())
        gradle = (ROOT/'manager/app/build.gradle.kts').read_text()
        self.assertIn(f'versionName = "{prop["version"]}"', gradle)
        self.assertIn(f'versionCode = {prop["versionCode"]}', gradle)
        package = (ROOT/'archdaemon/Cargo.toml').read_text().split('[[bin]]')[0]
        self.assertIn(f'version = "{prop["version"]}"', package.splitlines())

    def test_dual_abi_zip(self):
        shutil.copytree(ROOT/'mainfiles', self.root/'mainfiles', ignore=shutil.ignore_patterns('system'))
        arm64 = self.write('mainfiles/system/bin/PingPimp-arm64', '')
        arm64.write_bytes(b'\x7fELF\x02\x01' + bytes(10) + b'\x03\x00\xb7\x00' + bytes(44))
        arm32 = self.write('mainfiles/system/bin/PingPimp-arm', '')
        arm32.write_bytes(b'\x7fELF\x01\x01' + bytes(10) + b'\x03\x00\x28\x00' + bytes(44))
        apk = self.root/'manager.apk'
        with zipfile.ZipFile(apk, 'w') as source:
            source.writestr('lib/arm64-v8a/libnetmerge.so', b'jni')
            source.writestr('lib/armeabi-v7a/libnetmerge.so', b'jni')
        build = 'sh mainfiles/build.sh manager.apk out'
        self.env['PYTHON'] = sys.executable
        result = self.run_shell(build)
        self.assertEqual(result.returncode, 0, result.stderr)
        with zipfile.ZipFile(self.root/'out/PingPimp-12.15.1.zip') as z:
            self.assertEqual(z.read('PingPimp.apk'), apk.read_bytes())
            self.assertEqual(z.read('system/bin/PingPimp-arm64'), arm64.read_bytes())
            self.assertEqual(z.read('system/bin/PingPimp-arm'), arm32.read_bytes())
            for name in ('system/bin/PingPimp-arm64', 'system/bin/PingPimp-arm'):
                self.assertEqual(z.getinfo(name).external_attr >> 16 & 0o777, 0o755)
            self.assertIn('action.sh', z.namelist())
            self.assertIn('system.prop', z.namelist())
            for file, name in [(apk,'apk'), (arm64,'binary-arm64'), (arm32,'binary-arm')]:
                self.assertEqual(z.read(name+'.sha256').decode().strip(), hashlib.sha256(file.read_bytes()).hexdigest())
        valid = apk.read_bytes()
        for libs in [[], ['lib/arm64-v8a/libnetmerge.so'],
                     ['lib/arm64-v8a/libnetmerge.so', 'lib/armeabi-v7a/libnetmerge.so',
                      'lib/x86/libnetmerge.so'],
                     ['lib/arm64-v8a/libnetmerge.so', 'lib/armeabi-v7a/libnetmerge.so',
                      'lib/armeabi-v7a/libpingtweak.so']]:
            with self.subTest(libs=libs):
                with zipfile.ZipFile(apk, 'w') as source:
                    for lib in libs:
                        source.writestr(lib, b'jni')
                rejected = self.run_shell(build)
                self.assertNotEqual(rejected.returncode, 0)
                self.assertIn('Expected ARM manager', rejected.stderr)
        apk.write_bytes(valid)
        arm32.write_bytes(b'invalid')
        self.assertNotEqual(self.run_shell(build).returncode, 0)

    def module_fixture(self):
        mod = 'adb/modules/pingtweakd/'
        for src in (ROOT/'mainfiles').glob('*.sh'):
            self.write(mod + src.name, src.read_text().replace('/data/adb/', 'adb/'))
        self.write(mod+'PingPimp.apk','apk')
        self.write(mod+'system/bin/PingPimp','#!/bin/sh\necho "$*" >> attempts\nexit "$FAIL"\n')
        for suffix in ('arm64', 'arm'):
            payload = f'{suffix}\n'
            self.write(mod+f'system/bin/PingPimp-{suffix}', payload)
            self.write(mod+f'binary-{suffix}.sha256', hashlib.sha256(payload.encode()).hexdigest()+'\n')
        for name,file in [('apk','PingPimp.apk'),('binary','system/bin/PingPimp')]:
            self.write(mod+name+'.sha256',hashlib.sha256((self.root/mod/file).read_bytes()).hexdigest()+'\n')
        self.write('bin/pm', '#!/bin/sh\necho "$*" >> pm_calls\nexit "$PM"\n')
        self.write('bin/getprop', '#!/bin/sh\necho arm64-v8a\n')
        self.write('bin/sleep', '#!/bin/sh\nexit 0\n')
        if os.name == 'nt':
            self.write('bin/sha256sum', '''#!/bin/sh
python -c 'import hashlib,sys; print(hashlib.sha256(open(sys.argv[1],"rb").read()).hexdigest())' "$1"
''')
        self.env.update(FAIL='0',PM='1')
        return 'export PATH="$PWD/bin:$PATH" MODPATH=adb/modules/pingtweakd\n'

    def customize_fixture(self):
        mod = 'adb/modules/pingtweakd/'
        for src in (ROOT/'mainfiles').glob('*.sh'):
            self.write(mod + src.name, src.read_text().replace('/data/adb/', 'adb/'))
        self.write(mod+'PingPimp.apk','apk')
        self.write(mod+'system/bin/PingPimp','stale\n')
        for suffix, data in [('arm64', 'aarch64 payload\n'), ('arm', 'arm32 payload\n')]:
            self.write(mod+f'system/bin/PingPimp-{suffix}', data)
            self.write(mod+f'binary-{suffix}.sha256', hashlib.sha256(data.encode()).hexdigest()+'\n')
        self.write(mod+'apk.sha256', hashlib.sha256(b'apk').hexdigest()+'\n')
        self.write('bin/pm', '#!/bin/sh\nexit 0\n')
        self.write('bin/timeout', '#!/bin/sh\n[ "$1" = 60 ] || exit 2\nshift\nexec "$@"\n')
        self.write('bin/sha256sum', '''#!/bin/sh
python -c 'import hashlib,sys; print(hashlib.sha256(open(sys.argv[1],"rb").read()).hexdigest())' "$1"
''')
        self.write('bin/ln', '#!/bin/sh\necho "$*" >> links\nexit 0\n')
        for path in ('adb/ap/bin', 'adb/ksu/bin'):
            (self.root / path).mkdir(parents=True, exist_ok=True)
        self.env.update(PM='0')
        return '''export PATH="$PWD/bin:$PATH" MODPATH=adb/modules/pingtweakd
abort() { echo "$*"; exit 1; }
ui_print() { echo "$*"; }
set_perm_recursive() { :; }
set_perm() { :; }
API=26
'''

    def test_customize_detects_root_manager_precedence(self):
        for variables, expected in [
                ({'APATCH': 'true', 'KSU': 'true', 'KSU_NEXT': 'true', 'MAGISK_VER_CODE': '27000'}, 'APatch'),
                ({'KSU': 'true', 'KSU_NEXT': 'true'}, 'KernelSU Next'),
                ({'KSU': 'true'}, 'KernelSU'),
                ({'MAGISK_VER_CODE': '27000'}, 'Magisk')]:
            with self.subTest(expected=expected):
                setup = self.customize_fixture()
                run = self.run_shell(setup + '. "$MODPATH/customize.sh"', ARCH='arm64', **variables)
                self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
                self.assertIn(f'Method     : {expected}', run.stdout)
        setup = self.customize_fixture()
        run = self.run_shell(setup + '. "$MODPATH/customize.sh"', ARCH='arm64',
                             APATCH='true', KSU='true', KSU_NEXT='true')
        self.assertIn('adb/ap/bin/PingPimp', (self.root/'links').read_text())
        self.assertIn('adb/ksu/bin/PingPimp', (self.root/'links').read_text())

    def test_customize_selects_arm_payload(self):
        setup = self.customize_fixture()
        run = self.run_shell(setup + '. "$MODPATH/customize.sh"', ARCH='arm', MAGISK_VER_CODE='27000')
        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
        self.assertEqual((self.root/'adb/modules/pingtweakd/system/bin/PingPimp').read_text(), 'arm32 payload\n')

    def test_customize_normalizes_selected_binary_checksum(self):
        setup = self.customize_fixture()
        run = self.run_shell(setup + '. "$MODPATH/customize.sh"', ARCH='arm64', MAGISK_VER_CODE='27000')
        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
        selected = self.root/'adb/modules/pingtweakd/system/bin/PingPimp'
        checksum = self.root/'adb/modules/pingtweakd/binary.sha256'
        self.assertEqual(checksum.read_text(), hashlib.sha256(selected.read_bytes()).hexdigest()+'\n')

    def test_customize_rejects_unknown_root_manager(self):
        setup = self.customize_fixture()
        run = self.run_shell(setup + '. "$MODPATH/customize.sh"', ARCH='arm64',
                             APATCH='', KSU='', KSU_NEXT='', MAGISK_VER_CODE='')
        self.assertNotEqual(run.returncode, 0)
        self.assertIn('root manager', run.stdout.lower())

    def test_customize_rejects_unsupported_architecture(self):
        setup = self.customize_fixture()
        run = self.run_shell(setup + '. "$MODPATH/customize.sh"', ARCH='x86', MAGISK_VER_CODE='27000')
        self.assertNotEqual(run.returncode, 0)
        self.assertIn('arm64-v8a or armeabi-v7a', run.stdout)

    def test_customize_removes_unselected_payloads(self):
        setup = self.customize_fixture()
        run = self.run_shell(setup + '. "$MODPATH/customize.sh"', ARCH='arm64', MAGISK_VER_CODE='27000')
        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
        mod = self.root/'adb/modules/pingtweakd'
        self.assertFalse((mod/'system/bin/PingPimp-arm64').exists())
        self.assertFalse((mod/'system/bin/PingPimp-arm').exists())

    def test_manager_install_failure_is_nonfatal(self):
        self.write('bin/timeout', '#!/bin/sh\n[ "$1" = 60 ] || exit 2\nshift\n[ "$PM" != stuck ] || { echo expired; exit 124; }\nexec "$@"\n')
        def setup_for_run():
            return self.module_fixture() + '''
        abort() { echo "$*"; exit 1; }
        ui_print() { echo "$*"; }
        set_perm_recursive() { :; }
        set_perm() { echo "$*" >> modes; }
        MAGISK_VER_CODE=27000 API=26
        . "$MODPATH/customize.sh"
        '''
        for code in ('1','127','0'):
            setup = setup_for_run()
            run = self.run_shell(setup, ARCH='arm64', PM=code)
            self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
            if code != '0': self.assertIn('PingPimp.apk', run.stdout)
        timed = self.run_shell(setup_for_run(), ARCH='arm64', PM='stuck')
        self.assertEqual(timed.returncode,0)
        self.assertIn('expired', timed.stdout)
        self.assertIn('Extract PingPimp.apk', timed.stdout)
        self.assertIn('system/bin/PingPimp 0 0 0755',(self.root/'modes').read_text())
        self.assertNotEqual(self.run_shell(setup, ARCH='arm').returncode,0)
        self.write('adb/modules/pingtweakd/apk.sha256','invalid')
        self.assertNotEqual(self.run_shell(setup, ARCH='arm64').returncode,0)
        self.assertEqual((self.root/'pm_calls').read_text().splitlines(), ['install -r -S 3']*3)

    def test_boot_without_apk(self):
        script = self.module_fixture() + 'sh "$MODPATH/service.sh"'
        (self.root/'adb/modules/pingtweakd/PingPimp.apk').unlink()
        run = self.run_shell(script, FAIL='1')
        self.assertFalse((self.root/'pm_calls').exists())
        self.assertEqual((self.root/'attempts').read_text().splitlines(), ['daemon']*4, run.stderr)
        self.write('adb/modules/pingtweakd/binary.sha256','invalid')
        self.assertNotEqual(self.run_shell(script).returncode,0)
        self.assertEqual(len((self.root/'attempts').read_text().splitlines()),4)

    def test_module_only_restore(self):
        self.module_fixture()
        self.write('adb/pingpimp/config.json', '{}')
        if os.name == 'nt':
            self.write('bin/chmod', '#!/bin/sh\nexit 0\n')
            self.write('bin/seq', '#!/bin/sh\necho 1\n')
        result = self.run_shell('export FAIL=1 PATH="$PWD/bin:$PATH"\nsh adb/modules/pingtweakd/uninstall.sh')
        self.assertFalse((self.root/'attempts').exists(), 'uninstall attempted restore at post-fs-data')
        self.assertEqual(result.returncode, 0, result.stderr)
        shutil.rmtree(self.root/'adb/modules/pingtweakd')
        script = 'adb/service.d/pingtweakd-restore.sh'
        ready = 'export PATH="$PWD/bin:$PATH"\ngetprop() { echo 1; }\nsleep() { :; }\n. ' + script
        self.assertNotEqual(self.run_shell(ready, FAIL='1').returncode, 0)
        self.assertTrue((self.root/script).exists())
        self.assertTrue((self.root/'adb/pingpimp/config.json').exists())
        retry = self.run_shell(ready, FAIL='0')
        self.assertEqual(retry.returncode, 0, retry.stderr)
        self.assertFalse((self.root/script).exists())
        self.assertFalse((self.root/'adb/pingpimp').exists())
        self.assertIn('daemon --restore', (self.root/'attempts').read_text())
        self.assertFalse((self.root/'pm_calls').exists())

    def test_telegram_sends_only_release_zip(self):
        self.write('stage/release/PingPimp-12.15.1.zip', 'matched')
        self.write('stage/debug/PingPimp-12.15.1.zip', 'wrong')
        script = (ROOT/'release/telegram/post.sh').read_text()
        post = script[script.index('MODULE="${STAGE_DIR}'):]
        result = self.run_shell('''
            STAGE_DIR=stage STAGING_DIR=. VERSION_NAME=12.15.1 RUN_MODE=test
            PAYLOAD_FILE=payload RESPONSE_FILE=response
            log() { :; }
            jq() { :; }
            telegram_api_call() { echo "$*" >> sent; }
        ''' + post)
        self.assertEqual(result.returncode, 0, result.stderr)
        sent = (self.root/'sent').read_text()
        self.assertEqual(sent.count('sendDocument'), 1)
        self.assertIn('stage/release/PingPimp-12.15.1.zip', sent)
        self.assertNotIn('stage/debug', sent)

    def native_fixture(self):
        self.write("scripts/build-rust.sh", (ROOT / "scripts/build-rust.sh").read_text())
        tools = "ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/"
        for name in ["llvm-ar", "llvm-strip", "aarch64-linux-android26-clang",
                     "armv7a-linux-androideabi26-clang", "x86_64-linux-android26-clang"]:
            self.write(tools + name, "#!/bin/sh\nexit 0\n")
        self.write("bin/cargo", """#!/bin/sh
printf '%s|%s|%s\n' "$*" "${CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER:-}" "${CC_armv7_linux_androideabi:-}" >> cargo_calls
exit 0
""")
        self.write(tools + "llvm-nm", """#!/bin/sh
case "${NM_MODE:-good}" in
    prefix) printf '00001000 T Java_netmerge_Native_startMonitor\n'; exit 0 ;;
    undefined) printf '         U Java_netmerge_Native_start\n'; exit 0 ;;
    failed) exit 7 ;;
esac
printf '00001000 T Java_netmerge_Native_start\n'
if [ "${LARGE_NM:-0}" = 1 ]; then
    awk 'BEGIN { for (i=0; i<100000; i++) print "00002000 T other_symbol_" i }'
fi
""")
        self.write(tools + "llvm-readelf", """#!/bin/sh
if [ "$1" = -h ]; then
    printf '  Type: DYN (Position-Independent Executable file)\n'
    exit 0
fi
case "${ELF_MODE:-good}" in
    failed) exit 7 ;;
    empty) printf 'No program headers\n' ;;
    bad) printf '  LOAD 0 0 0 0 0 R E 0x1000\n' ;;
    tweak_bad)
        case "$2" in */PingPimp) printf '  LOAD 0 0 0 0 0 R E 0x1000\n';;
        *) printf '  LOAD 0 0 0 0 0 R E 0x4000\n';; esac ;;
    *) printf '  LOAD 0 0 0 0 0 R E 0x4000\n' ;;
esac
""")
        for triple in ["aarch64-linux-android", "armv7-linux-androideabi", "x86_64-linux-android"]:
            self.write(f"rust/netmerge/target/{triple}/release/libnetmerge.so", "fixture")
            self.write(f"archdaemon/target/{triple}/release/PingPimp", "fixture")
        self.env["PATH"] = str(self.root / "bin") + os.pathsep + self.env["PATH"]
        # Use a relative path so MSYS and Unix receive the same toolchain path.
        self.env["ANDROID_NDK_HOME"] = "ndk"

    def test_native_large_symbol_table_does_not_fail_with_sigpipe(self):
        self.native_fixture()
        result = self.run_shell('"$BASH" scripts/build-rust.sh\n', LARGE_NM="1")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
    def test_native_split(self):
        self.native_fixture()
        result = self.run_shell('"$BASH" scripts/build-rust.sh\n')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue((self.root / 'mainfiles/system/bin/PingPimp').is_file())
        native = self.root / "manager/app/src/main/jniLibs"
        self.assertEqual(sorted(p.name for p in native.iterdir()), ["arm64-v8a", "armeabi-v7a"])
        for abi in ('arm64-v8a', 'armeabi-v7a'):
            self.assertEqual([p.name for p in (native / abi).glob('*.so')], ['libnetmerge.so'])
        self.assertTrue((self.root / 'mainfiles/system/bin/PingPimp-arm64').is_file())
        self.assertTrue((self.root / 'mainfiles/system/bin/PingPimp-arm').is_file())

    def test_native_uses_arm32_toolchain(self):
        self.native_fixture()
        result = self.run_shell('"$BASH" scripts/build-rust.sh\n')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        calls = (self.root / 'cargo_calls').read_text()
        self.assertIn('--target armv7-linux-androideabi', calls)
        self.assertIn('armv7a-linux-androideabi26-clang', calls)

    def test_native_alignment_rejects_failed_empty_and_small_headers(self):
        self.native_fixture()
        for mode in ["failed", "empty", "bad", "tweak_bad"]:
            with self.subTest(mode=mode):
                result = self.run_shell('"$BASH" scripts/build-rust.sh\n', ELF_MODE=mode)
                self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_native_requires_inspection_tools(self):
        self.native_fixture()
        for name in ["llvm-nm", "llvm-readelf"]:
            with self.subTest(tool=name):
                tool = self.root / "ndk/toolchains/llvm/prebuilt/linux-x86_64/bin" / name
                body = tool.read_text()
                tool.unlink()
                result = self.run_shell('"$BASH" scripts/build-rust.sh\n')
                self.write(str(tool.relative_to(self.root)), body)
                self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_native_requires_defined_exact_jni_symbol(self):
        self.native_fixture()
        for mode in ["prefix", "undefined", "failed"]:
            with self.subTest(mode=mode):
                result = self.run_shell('"$BASH" scripts/build-rust.sh\n', NM_MODE=mode)
                self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_release_tag_is_data_and_slashes_are_safe_in_asset_name(self):
        self.write("manager/app/build/outputs/apk/release/PingPimp-12.15.1.zip", "zip")
        tag = 'v$(touch${IFS}INJECTED)/candidate'
        script = workflow_step("Stage release ZIP").replace(
            "${{ steps.meta.outputs.release_tag }}", tag)
        result = self.run_shell(script, RELEASE_TAG=tag)
        self.assertFalse((self.root / "INJECTED").exists(), result.stdout + result.stderr)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(len(list((self.root / "release-out").glob("PingPimp-12.15.1.zip"))), 1)

    def test_release_requires_complete_signing_secrets_but_test_build_does_not(self):
        script = workflow_step("Release signing key")
        for ref_type, run_mode, should_pass in [("tag", "", False),
                                               ("branch", "Release", False),
                                               ("branch", "Test", True)]:
            with self.subTest(ref_type=ref_type, run_mode=run_mode):
                result = self.run_shell(script, KEYSTORE_BASE64="", KEYSTORE_PASSWORD="",
                                        KEY_ALIAS="", KEY_PASSWORD="", RUNNER_TEMP=".",
                                        GITHUB_ENV="github-env", GITHUB_REF_TYPE=ref_type,
                                        RUN_MODE_INPUT=run_mode)
                self.assertEqual(result.returncode == 0, should_pass,
                                 result.stdout + result.stderr)

    def test_telegram_link_cannot_inject_html_through_release_tag(self):
        post = (ROOT / "release/telegram/post.sh").read_text()
        helpers = post[post.index("escape_html() {"):post.index("# Guard rails")]
        url = 'https://github.com/owner/repo/releases/tag/v"><b>injected</b>'
        result = self.run_shell(helpers + '\nhtml_link "$LINK_URL" "Release"\n', LINK_URL=url)
        self.assertEqual(result.returncode, 0, result.stderr)
        tags = []

        class Parser(HTMLParser):
            def handle_starttag(self, tag, attrs):
                tags.append((tag, attrs))

        Parser().feed(result.stdout)
        self.assertEqual(tags, [("a", [("href", url)])])

    def signer_fixture(self, body):
        self.write("sdk/build-tools/1/apksigner", "#!/bin/sh\n" + body)
        self.write("manager/app/build.gradle.kts", 'versionName = "12.14.0"\nversionCode = 12140\n')
        self.env["ANDROID_HOME"] = "sdk"

    def test_invalid_apk_signature_stops_release(self):
        self.signer_fixture("exit 1\n")
        result = self.run_shell(workflow_step("Show signing certificate"))
        self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_metadata_large_certificate_output_stays_single_line(self):
        self.signer_fixture("""printf 'Signer #1 certificate DN: CN=Release\n'
awk 'BEGIN { for (i=0; i<100000; i++) print "additional verifier detail " i }'
""")
        result = self.run_shell(workflow_step("Collect build metadata"),
                                GITHUB_OUTPUT="outputs", GITHUB_REF_TYPE="branch",
                                RUN_MODE_INPUT="Test")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual((self.root / "outputs").read_text().splitlines(),
                         ["version_name=12.14.0", "version_code=12140",
                          "cert_dn=CN=Release", "release_tag="])


if __name__ == "__main__":
    unittest.main(verbosity=2)
