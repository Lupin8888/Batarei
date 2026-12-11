import json, sys, urllib.request, pathlib
# С 0.32 общая группа закрыта: открыт только номер версии /app. Устройства — в личных пространствах /s/<uid>,
# смотреть их в консоли Firebase (Realtime Database → Data).
root = pathlib.Path(sys.argv[1])
props = dict(l.split("=", 1) for l in (root / "firebase.properties").read_text().splitlines() if "=" in l and not l.startswith("#"))
a = json.loads(urllib.request.urlopen(f"{props['dbUrl']}/app.json", timeout=60).read())
print("app:", {k: a.get(k) for k in ("code", "name")})
