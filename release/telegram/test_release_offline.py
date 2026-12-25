"""Offline build/release regressions. Run with Python 3 and Bash on PATH.

PINGPIMP_TEST_BASH can point to Git for Windows' usr/bin/sh.exe (GNU Bash).
All native tools and Telegram calls are replaced inside temporary fixtures.
"""
import os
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

    def run_shell(self, script, **env):
        path = self.write("case.sh", script)
        return subprocess.run([BASH, "-e", "-o", "pipefail", path.name],
                              cwd=self.root, env={**self.env, **env},
                              text=True, capture_output=True, timeout=30)

    def test_module_removal_waits_for_android_and_keeps_failed_restore(self):
        for name in ['uninstall.sh', 'restore.sh']:
            source = ROOT / 'module' / name
            if source.exists():
                self.write('adb/modules/pingtweakd/' + name, source.read_text().replace('/data/adb/', 'adb/'))
        self.write('adb/pingpimp/config.json', '{}')
        self.write('adb/modules/pingtweakd/pingtweakd', '#!/bin/sh\necho "$*" >> attempts\nexit "$FAIL"\n')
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

    def test_telegram_pairs_release_with_its_module(self):
        self.write('stage/release/app-release.apk', 'apk')
        self.write('stage/release/pingtweakd-12.15.0.zip', 'matched')
        self.write('stage/debug/pingtweakd-12.15.0.zip', 'wrong')
        script = (ROOT/'release/telegram/post.sh').read_text()
        post = script[script.index('APK="$(find'):]
        result = self.run_shell('''
            STAGE_DIR=stage STAGING_DIR=. VERSION_NAME=12.15.0 RUN_MODE=test
            PAYLOAD_FILE=payload RESPONSE_FILE=response
            log() { :; }
            jq() { :; }
            telegram_api_call() { echo "$*" >> sent; }
        ''' + post)
        self.assertEqual(result.returncode, 0, result.stderr)
        sent = (self.root/'sent').read_text()
        self.assertIn('PingPimp-12.15.0-test.apk', sent)
        self.assertIn('stage/release/pingtweakd-12.15.0.zip', sent)
        self.assertNotIn('stage/debug', sent)

    def native_fixture(self):
        self.write("scripts/build-rust.sh", (ROOT / "scripts/build-rust.sh").read_text())
        tools = "ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/"
        for name in ["llvm-ar", "llvm-strip", "aarch64-linux-android26-clang",
                     "armv7a-linux-androideabi26-clang", "x86_64-linux-android26-clang"]:
            self.write(tools + name, "#!/bin/sh\nexit 0\n")
        self.write("bin/cargo", "#!/bin/sh\nexit 0\n")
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
        self.assertEqual([p.name for p in native.iterdir()], ["arm64-v8a"])
        self.assertEqual([p.name for p in (native / 'arm64-v8a').glob('*.so')], ['libnetmerge.so'])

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
        self.write("app/build/outputs/apk/release/app-release.apk", "apk")
        tag = 'v$(touch${IFS}INJECTED)/candidate'
        script = workflow_step("Stage release APK").replace(
            "${{ steps.meta.outputs.release_tag }}", tag)
        result = self.run_shell(script, RELEASE_TAG=tag)
        self.assertFalse((self.root / "INJECTED").exists(), result.stdout + result.stderr)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(len(list((self.root / "release-out").glob("*.apk"))), 1)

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
        self.write("app/build.gradle.kts", 'versionName = "12.14.0"\nversionCode = 12140\n')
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
