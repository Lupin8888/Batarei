/**
 * Seed Auth + RTDB emulators for Android instrumented A→B proof.
 * Creates email users (Auth-assigned uids), writes emulator-users.json,
 * and seeds members/peers under those uids (rules disabled).
 *
 * Host-only. Android reaches emulators via 10.0.2.2 and reads UIDs from
 * instrumentation arguments (CI) or the JSON file path passed in.
 */
import { readFileSync, writeFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { initializeTestEnvironment } from "@firebase/rules-unit-testing";
import { ref, set } from "firebase/database";

const root = resolve(dirname(fileURLToPath(import.meta.url)), "../..");
const rules = readFileSync(resolve(root, "database.rules.json"), "utf8");
const OUT = resolve(dirname(fileURLToPath(import.meta.url)), "emulator-users.json");
const PROJECT = "batarei-family-test";
const AUTH = "http://127.0.0.1:9099";
const API_KEY = "fake-api-key-for-emulator";

const SPECS = [
  { key: "A", email: "uidA@family.test", password: "password-a" },
  { key: "B", email: "uidB@family.test", password: "password-b" },
];

async function clearAuthAccounts() {
  const res = await fetch(`${AUTH}/emulator/v1/projects/${PROJECT}/accounts`, {
    method: "DELETE",
  });
  if (!res.ok) {
    throw new Error(`clear auth accounts: ${res.status} ${await res.text()}`);
  }
}

async function createUser({ email, password }) {
  const res = await fetch(
    `${AUTH}/identitytoolkit.googleapis.com/v1/accounts:signUp?key=${API_KEY}`,
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email, password }),
    },
  );
  const body = await res.json();
  if (!res.ok || !body.localId) {
    throw new Error(`signUp ${email}: ${JSON.stringify(body)}`);
  }
  return { email, password, uid: body.localId };
}

async function main() {
  const ping = await fetch(`${AUTH}/`);
  if (!ping.ok) throw new Error("Auth emulator not reachable on :9099");

  await clearAuthAccounts();
  const users = {};
  for (const spec of SPECS) {
    const created = await createUser(spec);
    users[spec.key] = created;
    console.log("auth user", spec.key, created.uid, created.email);
  }

  const env = await initializeTestEnvironment({
    projectId: PROJECT,
    database: { rules, host: "127.0.0.1", port: 9000 },
  });
  try {
    await env.clearDatabase();
    await env.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.database();
      await set(ref(db, `family/config/members/${users.A.uid}`), true);
      await set(ref(db, `family/config/members/${users.B.uid}`), true);
      // One-way visibility: only B is a viewer (A publishes, B views)
      await set(ref(db, `family/config/viewers/${users.B.uid}`), true);
      await set(ref(db, "family/config/peers"), {
        [users.A.uid]: true,
        [users.B.uid]: true,
      });
    });
  } finally {
    await env.cleanup();
  }

  const fixture = {
    projectId: PROJECT,
    apiKey: API_KEY,
    host: "10.0.2.2",
    authPort: 9099,
    dbPort: 9000,
    dbUrl: "https://batarei-family-test.firebaseio.com",
    A: users.A,
    B: users.B,
  };
  writeFileSync(OUT, JSON.stringify(fixture, null, 2));
  console.log("wrote", OUT);
  console.log("seed_auth_rtdb_emulator: PASS");
}

main().catch((err) => {
  console.error("seed_auth_rtdb_emulator: FAIL", err);
  process.exit(1);
});
