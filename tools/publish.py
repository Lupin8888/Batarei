#!/usr/bin/env python3
"""Verify a Batarei release locally. Use --publish for an authorized deployment."""
import argparse
import base64
import json
import os
import re
import sys
import urllib.error
import urllib.request
from pathlib import Path
from urllib.parse import urlsplit
from zipfile import ZipFile

from verify_apks import verify, verify_rotation

ROOT = Path(__file__).resolve().parents[1]
MAX_APK_BYTES = 64 * 1024 * 1024


def get_properties(path):
    properties = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        name, sep, value = line.strip().partition("=")
        if sep and not name.startswith("#"):
            properties[name.strip()] = value.strip()
    return properties


def request(url, payload=None):
    headers = {"Content-Type": "application/json"} if payload is not None else {}
    body = json.dumps(payload).encode() if payload is not None else None
    with urllib.request.urlopen(urllib.request.Request(url, data=body, headers=headers), timeout=120) as response:
        if urlsplit(response.geturl()).scheme != "https":
            raise ValueError("Сервер перенаправил запрос за пределы HTTPS")
        return response.read(MAX_APK_BYTES + 1)


def object_response(url, payload=None):
    try:
        value = json.loads(request(url, payload))
    except ValueError:
        raise ValueError("Сервер вернул некорректный JSON") from None
    if not isinstance(value, dict):
        raise ValueError("Сервер вернул некорректный объект обновления")
    return value


def check_release_config(apk, config):
    keys = ("apiKey", "appId", "projectId", "dbUrl", "webClientId", "sheetId")
    if any(not config.get(key) for key in keys):
        raise ValueError("Для публикации заполните все поля firebase.properties, включая Google Sheets")
    database = urlsplit(config["dbUrl"])
    if database.scheme != "https" or not database.hostname or database.username is not None or database.query:
        raise ValueError("Некорректный URL Firebase")
    # R8 подставляет используемые строки BuildConfig в DEX. Проверяем фактическую
    # конфигурацию APK, чтобы CI-сборку без Firebase/Sheets нельзя было объявить.
    with ZipFile(apk) as archive:
        dex = [archive.read(name) for name in archive.namelist() if re.fullmatch(r"classes\d*\.dex", name)]
    if any(not any(config[key].encode() in entry for entry in dex) for key in keys):
        raise ValueError("Конфигурация Firebase или Sheets внутри APK отличается от указанной")


def publish(apk, phone, notes):
    config = get_properties(ROOT / "firebase.properties")
    check_release_config(apk, config)
    token = os.environ.get("BATAREI_UPLOADER_TOKEN", "")
    uploader = os.environ.get("BATAREI_UPLOADER_URL", "")
    parsed = urlsplit(uploader)
    if not token or parsed.scheme != "https" or parsed.netloc != "script.google.com" or not parsed.path.endswith("/exec"):
        raise ValueError("Укажите BATAREI_UPLOADER_URL (/exec) и BATAREI_UPLOADER_TOKEN")

    code, name = phone[1:3]
    feed = config["dbUrl"].rstrip("/") + "/app.json"
    status = object_response(uploader, {"token": token, "action": "status", "db": config["dbUrl"]})
    if status.get("protocol") != 2:
        raise ValueError("Загрузчик не подтвердил актуальное развёртывание и конфигурацию")
    current = object_response(feed)
    if type(current.get("code")) is not int or current["code"] >= code:
        raise ValueError("Публикуемая версия должна быть новее версии в /app")

    content = apk.read_bytes()
    if len(content) > MAX_APK_BYTES:
        raise ValueError("APK превышает максимально поддерживаемый клиентом размер")
    result = object_response(uploader, {
        "token": token, "name": f"batarei-v{name}.apk", "b64": base64.b64encode(content).decode(),
    })
    file_id = result.get("id")
    if not isinstance(file_id, str) or not re.fullmatch(r"[A-Za-z0-9_-]+", file_id):
        raise ValueError("Загрузчик не вернул идентификатор файла")
    download = f"https://drive.usercontent.google.com/download?id={file_id}&export=download&confirm=t"
    if request(download) != content:
        raise ValueError("Drive не отдаёт тот же APK по публичной ссылке. Объявление не обновлено")
    info = {"code": code, "name": name, "url": download, "notes": notes}
    if object_response(uploader, {"token": token, "action": "setApp", "app": info}).get("ok") is not True:
        raise ValueError("Загрузчик отклонил изменение /app. Проверьте публичное объявление")
    published = object_response(feed)
    if any(published.get(key) != value for key, value in info.items()):
        raise ValueError("После записи публичное объявление отличается от ожидаемого")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("notes", nargs="?", default="")
    parser.add_argument("--publish", action="store_true")
    parser.add_argument("--build-tools", type=Path)
    args = parser.parse_args()
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    local = ROOT / "local.properties"
    if not sdk and local.is_file():
        sdk = get_properties(local).get("sdk.dir")
    build_tools = args.build_tools or (Path(sdk) / "build-tools/35.0.0" if sdk else None)
    if build_tools is None:
        parser.error("Укажите --build-tools или ANDROID_HOME")
    expected = os.environ.get("BATAREI_RELEASE_CERT_SHA256", "").lower()
    previous = os.environ.get("BATAREI_PREVIOUS_CERT_SHA256", "").lower()
    rotate = bool(previous) and previous != expected
    if args.publish:
        if rotate and any(not re.fullmatch(r"[a-f0-9]{64}", v) for v in (previous, expected)):
            parser.error("Для выпуска с ротацией нужны проверенные BATAREI_PREVIOUS_CERT_SHA256 и BATAREI_RELEASE_CERT_SHA256")
        if not rotate and not re.fullmatch(r"[a-f0-9]{64}", expected):
            parser.error("Для same-cert выпуска нужен проверенный BATAREI_RELEASE_CERT_SHA256")
    try:
        if args.publish and rotate:
            phone, watch = verify_rotation(args.apk, build_tools, previous, expected)
            publish(args.apk, phone, args.notes)
        elif args.publish:
            phone, watch = verify(args.apk, build_tools, expected_cert=expected)
            publish(args.apk, phone, args.notes)
        else:
            phone, watch = verify(args.apk, build_tools, expected_cert=expected or None)
        action = "Опубликован" if args.publish else "Проверен локально"
        print(f"{action} APK {phone[2]} ({phone[1]}) с Wear {watch[2]} ({watch[1]})")
    except urllib.error.HTTPError as exc:
        sys.exit(f"Сервер публикации ответил HTTP {exc.code}")
    except (OSError, RuntimeError):
        sys.exit("Ошибка чтения APK, конфигурации или ответа сервера")
    except ValueError as exc:
        sys.exit(str(exc))


if __name__ == "__main__":
    main()
