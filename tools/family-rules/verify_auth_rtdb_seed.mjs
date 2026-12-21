/**
 * Host-side check: Auth sign-in + RTDB write/read with ID token (same path Android uses).
 * Run after seed_auth_rtdb_emulator.mjs while emulators are up.
 */
import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const dir = dirname(fileURLToPath(import.meta.url));
const users = JSON.parse(readFileSync(resolve(dir, "emulator-users.json"), "utf8"));
const AUTH = "http://127.0.0.1:9099";
const DB = "http://127.0.0.1:9000";
// Must match @firebase/rules-unit-testing projectId namespace (not *-default-rtdb).
const NS = users.projectId;

async function signIn(email, password) {
  const res = await fetch(
    `${AUTH}/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=${users.apiKey}`,
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email, password, returnSecureToken: true }),
    },
  );
  const body = await res.json();
  if (!res.ok || !body.idToken) throw new Error("signIn failed: " + JSON.stringify(body));
  return body;
}

async function dbPut(path, idToken, value) {
  const url = `${DB}/${path}.json?ns=${encodeURIComponent(NS)}&auth=${encodeURIComponent(idToken)}`;
  const res = await fetch(url, {
    method: "PUT",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(value),
  });
  const text = await res.text();
  if (!res.ok) throw new Error(`PUT ${path}: ${res.status} ${text}`);
  return text;
}

async function dbGet(path, idToken) {
  const url = `${DB}/${path}.json?ns=${encodeURIComponent(NS)}&auth=${encodeURIComponent(idToken)}`;
  const res = await fetch(url);
  const text = await res.text();
  if (!res.ok) throw new Error(`GET ${path}: ${res.status} ${text}`);
  return JSON.parse(text);
}

async function main() {
  const a = await signIn(users.A.email, users.A.password);
  if (a.localId !== users.A.uid) throw new Error("uid A mismatch");
  const member = await dbGet(`family/config/members/${users.A.uid}`, a.idToken);
  if (member !== true) throw new Error("A membership not true: " + member);

  const payload = {
    name: "phone_a",
    kind: "phone",
    pct: 81,
    ts: 1_700_000_000_000,
    charging: false,
    form: "",
    owner: "нв",
    badge: "НВ",
    badgeColor: -1073113,
    ownerUid: users.A.uid,
    deviceKey: "phone_a",
  };
  await dbPut(`family/live/${users.A.uid}/phone_a`, a.idToken, payload);

  const b = await signIn(users.B.email, users.B.password);
  const viewer = await dbGet(`family/config/viewers/${users.B.uid}`, b.idToken);
  if (viewer !== true) throw new Error("B viewer flag not true: " + viewer);
  const live = await dbGet(`family/live/${users.A.uid}`, b.idToken);
  if (!live?.phone_a || live.phone_a.pct !== 81 || live.phone_a.badge !== "НВ") {
    throw new Error("B could not read A's live: " + JSON.stringify(live));
  }
  const peersRes = await fetch(
    `${DB}/family/config/peers.json?ns=${encodeURIComponent(NS)}&auth=${encodeURIComponent(a.idToken)}`,
  );
  if (peersRes.ok) {
    throw new Error("Non-viewer A must NOT read peers");
  }
  console.log("verify_auth_rtdb_seed: PASS (one-way viewer B + badge HB)");
}

main().catch((err) => {
  console.error("verify_auth_rtdb_seed: FAIL", err);
  process.exit(1);
});
