#!/usr/bin/env python3
"""Build and verify phone and Wear APKs with an externally provisioned v3 signing lineage."""
import argparse
import os
import re
import subprocess
import tempfile
from pathlib import Path

from verify_apks import check_lineage, verify_rotation

ROOT = Path(__file__).resolve().parents[1]


def sign(source, target, apksigner, lineage, env):
    subprocess.run([
        str(apksigner), "sign", "--ks", env["BATAREI_KEYSTORE"],
        "--ks-key-alias", env["BATAREI_KEY_ALIAS"],
        "--ks-pass", "env:BATAREI_STORE_PASSWORD", "--key-pass", "env:BATAREI_KEY_PASSWORD",
        "--lineage", str(lineage), "--rotation-min-sdk-version", "28",
        "--v1-signing-enabled", "false", "--v2-signing-enabled", "false",
        "--v3-signing-enabled", "true", "--v4-signing-enabled", "false",
        "--out", str(target), str(source),
    ], env=env, check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gradle", type=Path, default=ROOT / "gradlew")
    parser.add_argument("--build-tools", type=Path, required=True)
    parser.add_argument("--lineage", type=Path, required=True)
    parser.add_argument("--previous-cert", required=True)
    parser.add_argument("--cert-sha256", required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    args = parser.parse_args()
    previous, current = args.previous_cert.lower(), args.cert_sha256.lower()
    if previous == current or any(not re.fullmatch(r"[0-9a-f]{64}", value) for value in (previous, current)):
        parser.error("Укажите разные ожидаемые SHA-256 прежнего и нового сертификатов")
    for key in ("BATAREI_KEYSTORE", "BATAREI_STORE_PASSWORD", "BATAREI_KEY_ALIAS", "BATAREI_KEY_PASSWORD"):
        if not os.environ.get(key):
            parser.error(f"Укажите {key}")
    apksigner = args.build_tools.resolve() / "apksigner"
    lineage = args.lineage.resolve()
    destination = args.output_dir.resolve()
    phone_name, watch_name = "batarei-phone-rotated.apk", "batarei-wear-rotated.apk"
    gradle = str(args.gradle.resolve())
    env = os.environ.copy()
    env["BATAREI_KEYSTORE"] = str(Path(env["BATAREI_KEYSTORE"]).resolve())
    env.pop("BATAREI_ROTATED_WEAR_APK", None)
    try:
        check_lineage(apksigner, lineage, previous, current)
        destination.mkdir(parents=True, exist_ok=True)
        if any((destination / name).exists() for name in (phone_name, watch_name)):
            raise ValueError("Используйте каталог без предыдущих APK")
        with tempfile.TemporaryDirectory(dir=destination) as work:
            watch, phone = Path(work) / watch_name, Path(work) / phone_name
            subprocess.run([gradle, ":wear:assembleRelease"], cwd=ROOT, env=env, check=True)
            sign(ROOT / "wear/build/outputs/apk/release/wear-release.apk", watch, apksigner, lineage, env)
            env["BATAREI_ROTATED_WEAR_APK"] = str(watch)
            subprocess.run([gradle, ":app:assembleRelease"], cwd=ROOT, env=env, check=True)
            sign(ROOT / "app/build/outputs/apk/release/app-release.apk", phone, apksigner, lineage, env)
            verify_rotation(phone, apksigner.parent, previous, current, wear_apk=watch)
            watch.rename(destination / watch_name)
            phone.rename(destination / phone_name)
    except (OSError, ValueError, subprocess.CalledProcessError) as exc:
        parser.exit(1, f"Сборка ротации: {exc}\n")
    print(f"Ротация проверена локально. APK: {destination}")


if __name__ == "__main__":
    main()
