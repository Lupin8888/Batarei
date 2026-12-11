#!/usr/bin/env python3
"""Check a phone APK and its embedded Wear APK without installing either."""
import argparse
import hashlib
import re
import subprocess
import tempfile
from pathlib import Path
from zipfile import ZipFile

PACKAGE = "com.example.gauges"


def output(tool, *args):
    result = subprocess.run([str(tool), *map(str, args)], capture_output=True, text=True)
    if result.returncode:
        raise ValueError(f"{Path(tool).name} не смог проверить APK")
    return result.stdout


def describe(apk, build_tools):
    badging = output(build_tools / "aapt2", "dump", "badging", apk)
    match = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging, re.M)
    if not match:
        raise ValueError("В APK нет package/versionCode/versionName")
    signing = output(build_tools / "apksigner", "verify", "--print-certs", apk)
    fingerprints = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([a-fA-F0-9]{64})$", signing, re.M)
    if len(fingerprints) != 1:
        raise ValueError("Ожидался один действительный сертификат APK")
    package, code, name = match.groups()
    is_watch = bool(re.search(r"^[ 	]*uses-feature: name='android\.hardware\.type\.watch'", badging, re.M))
    return package, int(code), name, is_watch, fingerprints[0].lower()


def verify(apk, build_tools, phone_version=None, wear_version=None, expected_cert=None, wear_apk=None):
    phone = describe(apk, build_tools)
    with tempfile.TemporaryDirectory() as work, ZipFile(apk) as archive:
        try:
            embedded = archive.read("assets/watch.apk")
        except KeyError as exc:
            raise ValueError("В APK телефона отсутствует assets/watch.apk") from exc
        if wear_apk is not None and embedded != wear_apk.read_bytes():
            raise ValueError("Вложенный Wear APK отличается от результата сборки Wear")
        watch_file = Path(work) / "watch.apk"
        watch_file.write_bytes(embedded)
        watch = describe(watch_file, build_tools)

    if phone[0] != PACKAGE or watch[0] != PACKAGE or phone[3] or not watch[3]:
        raise ValueError("Некорректный пакет или назначение APK телефона/часов")
    for label, actual, expected in (("телефона", phone, phone_version), ("часов", watch, wear_version)):
        if expected is not None and actual[1:3] != expected:
            raise ValueError(f"Версия APK {label} отличается от ожидаемой")
    if phone[4] != watch[4] or (expected_cert is not None and phone[4] != expected_cert.lower()):
        raise ValueError("Сертификаты телефона и часов не совпадают с ожидаемой подписью")
    return phone, watch


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--build-tools", type=Path, required=True)
    parser.add_argument("--phone", nargs=2, metavar=("CODE", "NAME"))
    parser.add_argument("--wear", nargs=2, metavar=("CODE", "NAME"))
    parser.add_argument("--wear-apk", type=Path)
    parser.add_argument("--cert-sha256")
    args = parser.parse_args()
    try:
        phone, watch = verify(
            args.apk, args.build_tools,
            (int(args.phone[0]), args.phone[1]) if args.phone else None,
            (int(args.wear[0]), args.wear[1]) if args.wear else None,
            args.cert_sha256, args.wear_apk,
        )
        digest = hashlib.sha256(args.apk.read_bytes()).hexdigest()
    except (OSError, ValueError, RuntimeError) as exc:
        parser.exit(1, f"Проверка APK: {exc}\n")
    print(f"{phone[0]} {phone[2]} ({phone[1]}), Wear {watch[2]} ({watch[1]}), SHA-256 APK {digest}")


if __name__ == "__main__":
    main()
