#!/usr/bin/env python3
"""Publish Batarei /app metadata directly to Firebase RTDB via least-privilege publisher Auth UID."""
import argparse
import hashlib
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

ALLOWED_URL_PREFIX = "https://github.com/Lupin8888/batarei-apk/releases/download/"
MAX_APK_BYTES = 64 * 1024 * 1024


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def http_json(url: str, payload=None, method: str = "GET"):
    headers = {"Content-Type": "application/json"} if payload is not None else {}
    body = json.dumps(payload).encode("utf-8") if payload is not None else None
    req = urllib.request.Request(url, data=body, headers=headers, method=method)
    with urllib.request.urlopen(req, timeout=60) as resp:
        return json.loads(resp.read().decode("utf-8"))


def verify_public_apk(url: str, expected_bytes: int, expected_sha256: str) -> None:
    if not url.startswith(ALLOWED_URL_PREFIX) or not url.endswith(".apk"):
        raise ValueError(f"URL не входит в разрешённый префикс {ALLOWED_URL_PREFIX}")
    req = urllib.request.Request(url, method="GET")
    with urllib.request.urlopen(req, timeout=180) as resp:
        if resp.status != 200:
            raise ValueError(f"Публичный APK вернул HTTP {resp.status}")
        ctype = (resp.headers.get("Content-Type") or "").lower()
        if ctype.startswith("text/html"):
            raise ValueError("Публичная ссылка вернула HTML вместо APK")
        data = resp.read(MAX_APK_BYTES + 1)
    if len(data) != expected_bytes:
        raise ValueError(f"Размер по ссылке ({len(data)}) != локальному APK ({expected_bytes})")
    actual_sha = sha256_bytes(data)
    if actual_sha != expected_sha256:
        raise ValueError(f"SHA-256 по ссылке ({actual_sha}) != локальному APK ({expected_sha256})")


def sign_in_publisher(api_key: str, email: str, password: str) -> str:
    endpoint = f"https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key={urllib.parse.quote(api_key)}"
    resp = http_json(endpoint, {"email": email, "password": password, "returnSecureToken": True}, method="POST")
    token = resp.get("idToken")
    if not isinstance(token, str) or not token:
        raise ValueError("Firebase Auth не вернул idToken для публикатора")
    return token


def main() -> None:
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--apk", type=Path, required=True)
    p.add_argument("--code", type=int, required=True)
    p.add_argument("--name", required=True)
    p.add_argument("--url", required=True)
    p.add_argument("--notes", default="")
    p.add_argument("--db-url", default=os.environ.get("BATAREI_FIREBASE_DB_URL", ""))
    p.add_argument("--api-key", default=os.environ.get("BATAREI_FIREBASE_API_KEY", ""))
    p.add_argument("--dry-run", action="store_true")
    args = p.parse_args()

    apk_bytes = args.apk.read_bytes()
    if not (0 < len(apk_bytes) <= MAX_APK_BYTES):
        sys.exit("Недопустимый размер APK")
    apk_sha = sha256_bytes(apk_bytes)

    if not args.url.startswith(ALLOWED_URL_PREFIX) or not args.url.endswith(".apk"):
        sys.exit(f"URL должен начинаться с {ALLOWED_URL_PREFIX} и оканчиваться на .apk")
    if args.code <= 0 or not re.fullmatch(r"[0-9A-Za-z._-]{1,32}", args.name):
        sys.exit("Некорректные code/name")

    payload = {
        "code": args.code,
        "name": args.name,
        "url": args.url,
        "notes": args.notes[:1000],
        "sha256": apk_sha,
    }

    if args.dry_run:
        print(json.dumps({"dryRun": True, "bytes": len(apk_bytes), "app": payload}, ensure_ascii=False, indent=2))
        return

    db_url = args.db_url.rstrip("/")
    api_key = args.api_key.strip()
    email = os.environ.get("BATAREI_PUBLISHER_EMAIL", "").strip()
    password = os.environ.get("BATAREI_PUBLISHER_PASSWORD", "")
    if not (db_url.startswith("https://") and api_key and email and password):
        sys.exit("Для публикации нужны db-url, api-key, BATAREI_PUBLISHER_EMAIL и BATAREI_PUBLISHER_PASSWORD")

    verify_public_apk(args.url, len(apk_bytes), apk_sha)

    feed_url = f"{db_url}/app.json"
    current = http_json(feed_url, method="GET") or {}
    cur_code = current.get("code", 0)
    if isinstance(cur_code, int) and cur_code >= args.code:
        sys.exit(f"Отказ отката: текущий /app code={cur_code} >= публикуемого {args.code}")

    id_token = sign_in_publisher(api_key, email, password)
    put_url = f"{feed_url}?auth={urllib.parse.quote(id_token)}"
    http_json(put_url, payload, method="PUT")

    published = http_json(feed_url, method="GET") or {}
    for k, v in payload.items():
        if published.get(k) != v:
            sys.exit(f"После записи поле /app.{k} не совпало с ожидаемым")
    print(f"PUBLISHED_OK: /app code={args.code} name={args.name} sha256={apk_sha}")


if __name__ == "__main__":
    try:
        main()
    except urllib.error.HTTPError as exc:
        sys.exit(f"HTTP error {exc.code}")
    except Exception as exc:
        sys.exit(f"Publish error: {exc}")
