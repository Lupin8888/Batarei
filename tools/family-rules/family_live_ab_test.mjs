/**
 * Live Firebase A→B on Database emulator (synthetic uids).
 * Proves: A publish CURRENT → B listen/read → payload shape for Store/Pick merge.
 * Does NOT claim Glance homescreen pixels.
 *
 * Run: npm test (via emulators:exec --only database)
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
const KOTLIN_FIXTURE = resolve(root, "app/src/test/resources/ab-live-fixture.json");
const PROJECT = "batarei-family-test";

function livePayload(ownerUid, deviceKey, kind, pct, owner = "badge") {
  return {
    name: deviceKey,
    kind,
    pct,
    ts: 1_700_000_000_000,
    charging: false,
    form: kind === "phone" ? "" : "",
    owner,
    ownerUid,
    deviceKey,
  };
}

/** Mirror of FamilyShare foreignSourceName + CircleSlots.key for pick identity. */
function foreignKey(ownerUid, kind, deviceKey) {
  return `${kind}|f/${ownerUid}/${deviceKey}`;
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
    });

    const a = env.authenticatedContext("uidA");
    const b = env.authenticatedContext("uidB");

    // A publishes CURRENT showcase (phone + watch + bt)
    await assertSucceeds(
      set(
        ref(a.database(), "family/live/uidA/phone_a"),
        livePayload("uidA", "phone_a", "phone", 81, "nick"),
      ),
    );
    await assertSucceeds(
      set(
        ref(a.database(), "family/live/uidA/watch_a"),
        livePayload("uidA", "watch_a", "watch", 55, "nick"),
      ),
    );
    await assertSucceeds(
      set(
        ref(a.database(), "family/live/uidA/bt_a"),
        livePayload("uidA", "bt_a", "bt", 22, "nick"),
      ),
    );

    // B listens/reads A's live subtree
    const snap = await assertSucceeds(get(ref(b.database(), "family/live/uidA")));
    const tree = snap.val();
    if (!tree || !tree.phone_a || !tree.watch_a || !tree.bt_a) {
      throw new Error("B did not receive A's live devices: " + JSON.stringify(tree));
    }
    if (tree.phone_a.pct !== 81 || tree.watch_a.kind !== "watch") {
      throw new Error("Unexpected live payload: " + JSON.stringify(tree));
    }

    // B cannot read A's private /s
    await assertFails(get(ref(b.database(), "s/uidA")));

    // Cross-check committed Kotlin fixture (Store→Pick path in FamilyAbWidgetPathTest)
    const committed = JSON.parse(readFileSync(KOTLIN_FIXTURE, "utf8"));
    for (const key of ["phone_a", "watch_a", "bt_a"]) {
      if (!tree[key] || tree[key].kind !== committed.live.uidA[key].kind) {
        throw new Error(`Live payload mismatch for ${key}`);
      }
      if (tree[key].pct !== committed.live.uidA[key].pct) {
        throw new Error(`pct mismatch for ${key}: ${tree[key].pct}`);
      }
    }
    const expectedKeys = [
      "phone|phone_b",
      foreignKey("uidA", "phone", "phone_a"),
      foreignKey("uidA", "watch", "watch_a"),
      foreignKey("uidA", "bt", "bt_a"),
    ];
    if (JSON.stringify(committed.expectedPickKeys) !== JSON.stringify(expectedKeys)) {
      throw new Error(
        "Kotlin fixture expectedPickKeys mismatch: " +
          JSON.stringify(committed.expectedPickKeys) +
          " vs " +
          JSON.stringify(expectedKeys),
      );
    }

    // Membership revoke A: B must lose read of leftover if we only clear members (restricted read)
    await env.withSecurityRulesDisabled(async (ctx) => {
      await update(ref(ctx.database()), {
        "family/config/members/uidA": null,
        "family/config/peers/uidA": null,
        // leave live in place to prove restricted read
      });
    });
    await assertFails(get(ref(b.database(), "family/live/uidA")));

    console.log("family_live_ab_test: PASS (A publish → B listen + fixture cross-check)");
  } finally {
    await env.cleanup();
  }
}

main().catch((err) => {
  console.error("family_live_ab_test: FAIL", err);
  process.exit(1);
});
