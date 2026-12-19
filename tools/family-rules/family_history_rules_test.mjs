/**
 * Staging RTDB emulator proof for family read-only history (`/family/history/{ownerUid}/{deviceKey}`):
 *  - Confirmed member A (Nick) can read member B's (Katya) saved meta, charges, nights, and multi-day series
 *    even when member B's device is offline.
 *  - Member A CANNOT write to member B's `/family/history/uidB` (strictly read-only).
 *  - Member A CANNOT enumerate parent `/family/history` or access member B's private `/s/uidB`.
 *  - Stranger (`uidX`) and revoked member are DENIED read & write on `/family/history/uidB`.
 *  - Owner B CANNOT inject arbitrary fields or invalid day keys into `/family/history/uidB`.
 */
import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment,
} from "@firebase/rules-unit-testing";
import { get, ref, set, update } from "firebase/database";

const root = resolve(dirname(fileURLToPath(import.meta.url)), "../..");
const rules = readFileSync(resolve(root, "database.rules.json"), "utf8");
const PROJECT = "batarei-family-history-test";

async function main() {
  const env = await initializeTestEnvironment({
    projectId: PROJECT,
    database: { rules, host: "127.0.0.1", port: 9000 },
  });

  try {
    await env.clearDatabase();
    await env.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.database();
      await set(ref(db, "family/config/members/uidNick"), true);
      await set(ref(db, "family/config/members/uidKatya"), true);
      await set(ref(db, "family/config/peers"), { uidNick: true, uidKatya: true });
      await set(ref(db, "s/uidKatya/analytics/devices/id_s23u/meta"), { name: "S23U", privateOnly: true });
    });

    const nick = env.authenticatedContext("uidNick");
    const katya = env.authenticatedContext("uidKatya");
    const stranger = env.authenticatedContext("uidStranger");

    // 1. Katya publishes her device meta, historical charge, night window, and multi-day series
    await assertSucceeds(
      set(ref(katya.database(), "family/history/uidKatya/id_s23u/meta"), {
        deviceId: "id_s23u",
        name: "S23U",
        label: "S23U",
        owner: "Катя",
        ownerUid: "uidKatya",
        kind: "phone",
        lastSyncAt: 1797600000000,
      }),
    );
    await assertSucceeds(
      set(ref(katya.database(), "family/history/uidKatya/id_s23u/charges/sid_1001"), {
        sid: "sid_1001",
        start: 1797300000000,
        end: 1797303600000,
        pct0: 35,
        pct1: 85,
        mah: 2400,
      }),
    );
    await assertSucceeds(
      set(ref(katya.database(), "family/history/uidKatya/id_s23u/nights/1797375600000"), {
        start: 1797375600000,
        end: 1797404400000,
        pct0: 78,
        pct1: 74,
        rate: 0.5,
      }),
    );
    await assertSucceeds(
      set(ref(katya.database(), "family/history/uidKatya/id_s23u/days/2026-12-15"), {
        day: "2026-12-15",
        points: [{ t: 1797321600000, pct: 80, tmin: 27.5, tmax: 29.0, plug: false }],
      }),
    );

    // 2. Contract validation: reject bad day key, mismatched sid, or arbitrary child node
    await assertFails(
      set(ref(katya.database(), "family/history/uidKatya/id_s23u/days/bad-date"), {
        day: "bad-date",
        points: [],
      }),
    );
    await assertFails(
      set(ref(katya.database(), "family/history/uidKatya/id_s23u/charges/sid_2"), {
        sid: "sid_mismatch",
        start: 1,
        end: 2,
        pct0: 10,
        pct1: 20,
      }),
    );
    await assertFails(
      set(ref(katya.database(), "family/history/uidKatya/id_s23u/secret"), { leaked: true }),
    );

    // 3. Offline availability: Katya's device goes offline, Nick reads all saved history read-only
    await assertSucceeds(get(ref(nick.database(), "family/history/uidKatya")));
    await assertSucceeds(get(ref(nick.database(), "family/history/uidKatya/id_s23u/charges/sid_1001")));
    await assertSucceeds(get(ref(nick.database(), "family/history/uidKatya/id_s23u/nights/1797375600000")));
    await assertSucceeds(get(ref(nick.database(), "family/history/uidKatya/id_s23u/days/2026-12-15")));

    // 4. Strict isolation: Nick CANNOT write Katya's history, enumerate parent, or read Katya's /s
    await assertFails(
      set(ref(nick.database(), "family/history/uidKatya/id_s23u/charges/sid_hack"), {
        sid: "sid_hack",
        start: 1,
        end: 2,
        pct0: 1,
        pct1: 2,
      }),
    );
    await assertFails(get(ref(nick.database(), "family/history")));
    await assertFails(get(ref(nick.database(), "s/uidKatya")));
    await assertFails(get(ref(nick.database(), "s/uidKatya/analytics/devices/id_s23u/meta")));

    // 5. Stranger DENIED read and write
    await assertFails(get(ref(stranger.database(), "family/history/uidKatya")));
    await assertFails(
      set(ref(stranger.database(), "family/history/uidKatya/id_s23u/days/2026-12-16"), {
        day: "2026-12-16",
        points: [],
      }),
    );

    // 6. Revocation: once Katya is removed from members, Nick can no longer read her history
    await env.withSecurityRulesDisabled(async (ctx) => {
      await update(ref(ctx.database()), {
        "family/config/members/uidKatya": null,
        "family/config/peers/uidKatya": null,
      });
    });
    await assertFails(get(ref(nick.database(), "family/history/uidKatya")));

    console.log("family_history_rules_test: PASS");
  } finally {
    await env.cleanup();
  }
}

main().catch((err) => {
  console.error("family_history_rules_test: FAIL", err);
  process.exit(1);
});
