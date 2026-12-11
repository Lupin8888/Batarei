#!/usr/bin/env python3
"""Публикация обновления «Батарей»: APK → Google Диск (через «Батареи: обновления») → номер версии в Firebase.
Запуск: python3 tools/publish.py app/build/outputs/apk/release/app-release.apk "Что нового"
"""
import base64, json, re, subprocess, sys, urllib.request, pathlib

root = pathlib.Path(__file__).resolve().parent.parent
apk, notes = sys.argv[1], (sys.argv[2] if len(sys.argv) > 2 else "")
props = dict(l.split("=", 1) for l in (root / "firebase.properties").read_text().splitlines() if "=" in l and not l.startswith("#"))
up_url = (root / "tools" / "uploader_url.txt").read_text().strip()
token = re.search(r"const TOKEN = '([^']+)'", (root / "apps-script/uploader/Code.gs").read_text()).group(1)

# версия из самого APK
sdk = next((l.split("=", 1)[1].strip() for l in (root / "local.properties").read_text().splitlines() if l.startswith("sdk.dir")),
           str(pathlib.Path.home() / "Android/Sdk"))
badging = subprocess.run([str(pathlib.Path(sdk) / "build-tools/35.0.0/aapt2"), "dump", "badging", apk],
                         capture_output=True, text=True).stdout
code = int(re.search(r"versionCode='(\d+)'", badging).group(1)); name = re.search(r"versionName='([^']+)'", badging).group(1)

def post(url, data, headers={"Content-Type": "application/json"}, method="POST"):
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    body = urllib.request.urlopen(req, timeout=300).read()
    try: return json.loads(body)
    except ValueError: sys.exit("Не JSON в ответе " + url.split("?")[0] + ": " + body[:300].decode("utf-8", "replace"))

res = post(up_url, json.dumps({"token": token, "name": f"batarei-v{name}.apk",
                               "b64": base64.b64encode(open(apk, "rb").read()).decode()}).encode())
if "id" not in res: sys.exit(f"Загрузчик ответил: {res}")
for w in res.get("warn", []): print("предупреждение загрузчика:", w)
dl = f"https://drive.usercontent.google.com/download?id={res['id']}&export=download&confirm=t"
# файл должен скачиваться без входа, иначе телефоны не обновятся
got = urllib.request.urlopen(dl, timeout=300).read()
if got != open(apk, "rb").read(): sys.exit("Файл по ссылке не совпадает с APK — /app не обновлён")

info = {"code": code, "name": name, "url": dl, "notes": notes}
# номер версии пишет загрузчик от имени владельца проекта: /app (0.32+) и /g/<группа>/app (старые версии)
r = post(up_url, json.dumps({"token": token, "action": "setApp", "app": info}).encode())
if not r.get("ok"): sys.exit(f"Номер версии не записан: {r}")
pub = json.loads(urllib.request.urlopen(f"{props['dbUrl']}/app.json", timeout=60).read())
if pub.get("code") != code: sys.exit(f"/app не обновился: {pub}")
print(json.dumps(info, ensure_ascii=False, indent=1))
