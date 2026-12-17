/**
 * Synthetic Auth + RTDB rules: membership, peers, restricted live read, telemetry validate.
 * Draft rules only — never production deploy from this script.
 *
 * From repo root:
 *   npx --yes firebase-tools@13 emulators:exec --only database \
 *     "npm --prefix tools/family-rules test"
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
const PROJECT = "batarei-family-test";

function livePayload(ownerUid, deviceKey, kind, pct, extra = {}) {
  return {
    name: deviceKey,
    kind,
    pct,
    ts: Date.now(),
    charging: false,
    form: "",
    owner: "badge",
    ownerUid,
    deviceKey,
    ...extra,
  };
}

async function main() {
  const env = await initializeTestEnvironment({
    projectId: PROJECT,
    database: { rules, host: "127.0.0.1", port: 9000 },
  });

  try {
    await env.clearDatabase();
    await env.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.database();
      await set(ref(db, "family/config/members/uidA"), true);
      await set(ref(db, "family/config/members/uidB"), true);
      await set(ref(db, "family/config/peers"), { uidA: true, uidB: true });
      await set(
        ref(db, "family/live/uidA/phone_a"),
        livePayload("uidA", "phone_a", "phone", 80),
      );
      await set(
        ref(db, "family/live/uidB/phone_b"),
        livePayload("uidB", "phone_b", "phone", 70),
      );
      await set(ref(db, "s/uidA/secret"), { note: "private" });
      await set(ref(db, "s/uidB/secret"), { note: "private" });
    });

    const a = env.authenticatedContext("uidA");
    const b = env.authenticatedContext("uidB");
    const stranger = env.authenticatedContext("uidX");

    // Own membership child readable; parent members list NOT readable
    await assertSucceeds(get(ref(a.database(), "family/config/members/uidA")));
    await assertSucceeds(get(ref(a.database(), "family/config/members/uidB")));
    await assertFails(get(ref(a.database(), "family/config/members")));

    // Peers index readable for members only
    await assertSucceeds(get(ref(a.database(), "family/config/peers")));
    await assertFails(get(ref(stranger.database(), "family/config/peers")));

    // Parent /family/live list NOT readable; per-owner path OK while member
    await assertFails(get(ref(a.database(), "family/live")));
    await assertSucceeds(get(ref(a.database(), "family/live/uidA")));
    await assertSucceeds(get(ref(a.database(), "family/live/uidB")));
    await assertFails(get(ref(stranger.database(), "family/live/uidA")));

    // /s isolation
    await assertSucceeds(get(ref(a.database(), "s/uidA")));
    await assertFails(get(ref(a.database(), "s/uidB")));

    // Write own live; reject foreign live write
    await assertSucceeds(
      set(
        ref(b.database(), "family/live/uidB/watch_b"),
        livePayload("uidB", "watch_b", "watch", 55),
      ),
    );
    await assertFails(
      set(
        ref(b.database(), "family/live/uidA/hack"),
        livePayload("uidA", "hack", "phone", 1),
      ),
    );

    // Telemetry contract: kind / pct / extra fields
    await assertFails(
      set(
        ref(b.database(), "family/live/uidB/car"),
        livePayload("uidB", "car", "car", 47),
      ),
    );
    await assertFails(
      set(
        ref(b.database(), "family/live/uidB/badpct"),
        livePayload("uidB", "badpct", "phone", 150),
      ),
    );
    await assertFails(
      set(
        ref(b.database(), "family/live/uidB/extra"),
        livePayload("uidB", "extra", "phone", 10, { history: [1, 2] }),
      ),
    );
    // Allowlist ($other.validate=false): arbitrary field must fail
    await assertFails(
      set(
        ref(b.database(), "family/live/uidB/arb"),
        livePayload("uidB", "arb", "phone", 10, { foo: "bar" }),
      ),
    );
    await assertFails(set(ref(a.database(), "family/config/members/uidX"), true));
    await assertFails(set(ref(a.database(), "family/config/peers/uidX"), true));

    // Removed member: Admin atomic delete members+peers+live; leftover live unreadable
    await env.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.database();
      await update(ref(db), {
        "family/config/members/uidB": null,
        "family/config/peers/uidB": null,
        "family/live/uidB": null,
      });
      // Simulate forgotten live cleanup: re-seed orphan live without membership
      await set(
        ref(db, "family/live/uidB/phone_b"),
        livePayload("uidB", "phone_b", "phone", 70),
      );
    });

    await assertFails(get(ref(a.database(), "family/live/uidB"))); // owner not in members
    await assertSucceeds(get(ref(a.database(), "family/live/uidA")));

    console.log("family_rules_test: PASS");
  } finally {
    await env.cleanup();
  }
}

main().catch((err) => {
  console.error("family_rules_test: FAIL", err);
  process.exit(1);
});
