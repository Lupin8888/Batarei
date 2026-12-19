/**
 * Staging isolation proof for least-privilege OTA publisher UID in Firebase RTDB emulator.
 * Verifies:
 *  - Publisher UID can perform monotonic /app updates with strict batarei-apk Releases URL.
 *  - Publisher UID is rejected on rollback, arbitrary URL, or extra fields in /app.
 *  - Publisher UID is strictly DENIED read & write on /s/*, /g/* (incl. /g/$group/app), and /cars/geely.
 *  - Regular users & anonymous clients can read /app but cannot write /app; normal /s/$uid and /g/$group/app reads stay intact.
 */
import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment,
} from "@firebase/rules-unit-testing";
import { get, ref, set } from "firebase/database";

const here = dirname(fileURLToPath(import.meta.url));
const rules = readFileSync(resolve(here, "staging-publisher.rules.json"), "utf8");
const PROJECT = "batarei-publisher-staging";

const GOOD_URL_50 = "https://github.com/Lupin8888/batarei-apk/releases/download/v0.50-code50/batarei-phone-v0.50.apk";
const GOOD_SHA = "a".repeat(64);

async function main() {
  const env = await initializeTestEnvironment({
    projectId: PROJECT,
    database: { rules, host: "127.0.0.1", port: 9000 },
  });

  try {
    await env.clearDatabase();
    await env.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.database();
      await set(ref(db, "app"), {
        code: 49,
        name: "0.49",
        url: "https://drive.usercontent.google.com/download?id=legacy&export=download&confirm=t",
        notes: "baseline 0.49",
      });
      await set(ref(db, "s/uidA/devices/ZF8"), { pct: 85, temp: 28.1 });
      await set(ref(db, "s/uidB/devices/S23U"), { pct: 44, temp: 28.0 });
      await set(ref(db, "g/legacyGroup/app"), { code: 49, name: "0.49" });
      await set(ref(db, "g/legacyGroup/devices/ZF8"), { pct: 76 });
      await set(ref(db, "cars/geely"), { charge: 51, fuel: 12 });
    });

    const anon = env.unauthenticatedContext();
    const userA = env.authenticatedContext("uidA", {
      email: "nngusarov@gmail.com",
      email_verified: true,
    });
    const publisher = env.authenticatedContext("uidPublisher", {
      email: "ota-publisher@batarei.local",
      email_verified: true,
    });

    // 1. Public read of /app works; anon & regular user cannot write /app
    await assertSucceeds(get(ref(anon.database(), "app")));
    await assertSucceeds(get(ref(userA.database(), "app")));
    await assertFails(set(ref(anon.database(), "app"), { code: 50, name: "0.50", url: GOOD_URL_50 }));
    await assertFails(set(ref(userA.database(), "app"), { code: 50, name: "0.50", url: GOOD_URL_50 }));

    // 2. Publisher UID can write valid monotonic 49 -> 50 with allowed APK-only repo URL
    await assertSucceeds(set(ref(publisher.database(), "app"), {
      code: 50, name: "0.50", url: GOOD_URL_50, notes: "Widget fix 0.50", sha256: GOOD_SHA,
    }));

    // 3. Publisher UID cannot rollback (50 -> 50 or 50 -> 49), use untrusted URL, or inject extra fields
    await assertFails(set(ref(publisher.database(), "app"), { code: 50, name: "0.50", url: GOOD_URL_50 }));
    await assertFails(set(ref(publisher.database(), "app"), { code: 49, name: "0.49", url: GOOD_URL_50 }));
    await assertFails(set(ref(publisher.database(), "app"), { code: 51, name: "0.51", url: "https://evil.example/batarei.apk" }));
    await assertFails(set(ref(publisher.database(), "app"), { code: 51, name: "0.51", url: GOOD_URL_50, extra: "denied" }));

    // 4. Publisher UID strict isolation on /s (read & write DENY, even own uid path)
    await assertFails(get(ref(publisher.database(), "s/uidA")));
    await assertFails(get(ref(publisher.database(), "s/uidA/devices/ZF8")));
    await assertFails(get(ref(publisher.database(), "s/uidB")));
    await assertFails(set(ref(publisher.database(), "s/uidA/devices/ZF8"), { pct: 1 }));
    await assertFails(set(ref(publisher.database(), "s/uidPublisher/test"), { ok: true }));

    // 5. Publisher UID strict isolation on /g (read & write DENY, including /g/$group/app)
    await assertFails(get(ref(publisher.database(), "g/legacyGroup")));
    await assertFails(get(ref(publisher.database(), "g/legacyGroup/devices")));
    await assertFails(get(ref(publisher.database(), "g/legacyGroup/app")));
    await assertFails(set(ref(publisher.database(), "g/legacyGroup/app"), { code: 50 }));
    await assertFails(set(ref(publisher.database(), "g/legacyGroup/devices/x"), { pct: 1 }));

    // 6. Publisher UID strict isolation on /cars/geely (read & write DENY)
    await assertFails(get(ref(publisher.database(), "cars/geely")));
    await assertFails(set(ref(publisher.database(), "cars/geely"), { charge: 99 }));

    // 7. Regular user access remains intact
    await assertSucceeds(get(ref(userA.database(), "s/uidA/devices/ZF8")));
    await assertFails(get(ref(userA.database(), "s/uidB/devices/S23U")));
    await assertSucceeds(get(ref(userA.database(), "g/legacyGroup/app")));
    await assertFails(get(ref(userA.database(), "g/legacyGroup/devices")));
    await assertSucceeds(get(ref(userA.database(), "cars/geely")));

    console.log("publisher_rules_test (staging isolation /app, /s, /g, /cars): PASS");
  } finally {
    await env.cleanup();
  }
}

main()
  .then(() => import("./family_history_rules_test.mjs"))
  .catch((err) => {
    console.error("publisher_rules_test: FAIL", err);
    process.exit(1);
  });
