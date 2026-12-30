#!/usr/bin/env python3
"""Offline, read-only acceptance checks for an UnoOne S1 candidate. No device required."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import sys
import zipfile


def require(ok, message):
    if not ok:
        raise ValueError(message)


def check_native(name, data):
    require(name.startswith("lib/arm64-v8a/"), f"Unexpected architecture in {name}")
    require(data[:6] == b"\x7fELF\x02\x01" and struct.unpack_from("<H", data, 18)[0] == 183,
            f"Expected little-endian arm64 ELF in {name}")
    start = struct.unpack_from("<Q", data, 32)[0]
    size, count = struct.unpack_from("<HH", data, 54)
    require(size >= 56 and start + count * size <= len(data), f"Bad native header in {name}")
    loads = []
    for i in range(count):
        kind, _, offset, address, _, _, _, alignment = struct.unpack_from(
            "<IIQQQQQQ", data, start + i * size)
        if kind == 1:
            loads.append(alignment >= 16384 and (address - offset) % 16384 == 0)
    require(loads and all(loads), f"Missing 16 KiB load alignment in {name}")


def check_apk(apk, variant, certificate, kit):
    def run(tool, *args):
        return subprocess.check_output([kit / tool, *args], text=True, encoding="utf8")

    require(apk.is_file(), "Expected an APK file")
    expected = certificate.lower().replace(":", "")
    require(re.fullmatch("[a-f0-9]{64}", expected), "Expected a trusted SHA-256 certificate digest")
    sign = run("apksigner", "verify", "--verbose", "--print-certs", apk)
    fingerprints = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]+)$",
                              sign, re.MULTILINE)
    require([s.lower() for s in fingerprints] == [expected], "Unexpected signer")
    require("cn=android debug" not in sign.lower(), "Development signer")
    run("zipalign", "-c", "-P", "16", "4", apk)
    badging = run("aapt", "dump", "badging", apk)
    private = variant == "accessibility"
    version = "0.12.0-beta" + ("-accessibility" if private else "")
    require(f"package: name='com.unoone.agent' versionCode='13' versionName='{version}'" in badging,
            "Wrong app, build number or variant")
    for entry in ("sdkVersion:'28'", "targetSdkVersion:'35'", "native-code: 'arm64-v8a'"):
        require(entry in badging.splitlines(), f"Missing {entry}")
    require("application-debuggable" not in badging, "Debuggable artifact")
    manifest = run("aapt", "dump", "xmltree", apk, "AndroidManifest.xml")
    require("DebugCommandReceiver" not in manifest, "Debug receiver in manifest")
    for marker in ("UnoOneAccessibilityService", "android.permission.BIND_ACCESSIBILITY_SERVICE",
                   "com.unoone.agent.ACCESSIBILITY_RELEASE"):
        require((marker in manifest) == private, f"Unexpected variant setting for {marker}")
    queries = re.search(r"^    E: queries\b.*?(?=^    E: |\Z)", manifest, re.M | re.S)
    for service in ("android.intent.action.TTS_SERVICE", "android.speech.RecognitionService"):
        require(queries and f'="{service}"' in queries.group(), f"Missing query for {service}")

    with zipfile.ZipFile(apk) as z:
        files = z.namelist()
        require(len(set(files)) == len(files) and z.testzip() is None, "Bad ZIP or duplicate entries")
        dex = [n for n in files if re.fullmatch(r"classes[0-9]*\.dex", n)]
        require(dex and not any(b"DebugCommandReceiver" in z.read(n) for n in dex),
                "Unexpected DEX contents")
        libs = [n for n in files if n.startswith("lib/") and n.endswith(".so")]
        for name in libs:
            check_native(name, z.read(name))
        vault = hashlib.sha256(z.read("lib/arm64-v8a/libunoone_android_vault_jni.so")).hexdigest()
        require(hashlib.sha256(z.read("unoone/potion2.q8")).hexdigest() ==
                "a6efe0c636ef3d7f64fe2aaae39e216c05a37547be2c561659efe5bcb6d0978d",
                "Unexpected recall resource")
        require(not any(n.lower().endswith((".jks", ".p12", ".keystore", ".gguf", ".safetensors"))
                        for n in files), "Unexpected asset in package")
    digest = hashlib.sha256()
    with apk.open("rb") as f:
        for chunk in iter(lambda: f.read(1048576), b""):
            digest.update(chunk)
    return dict(file=apk.name, version=version, version_code=13, sha256=digest.hexdigest(),
                signer_sha256=expected, dex_files=len(dex), arm64_libraries=len(libs),
                vault_sha256=vault, accessibility=private, bytes=apk.stat().st_size)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--variant", choices=("restricted", "accessibility"), required=True)
    parser.add_argument("--certificate", required=True, help="Trusted release certificate SHA-256")
    parser.add_argument("--tools", type=Path, default=Path(os.getenv("ANDROID_HOME", "")) /
                        "build-tools" / "35.0.0")
    args = parser.parse_args()
    try:
        result = check_apk(args.apk, args.variant, args.certificate, args.tools)
    except (KeyError, OSError, ValueError, struct.error, zipfile.BadZipFile,
            subprocess.CalledProcessError) as exc:
        print(f"Candidate rejected. {exc}", file=sys.stderr)
        return 1
    print(json.dumps(result, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
