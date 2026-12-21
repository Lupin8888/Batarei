/**
 * Synthetic Auth + RTDB rules: one-way family visibility (members vs viewers),
 * peers, restricted live read, and badge/badgeColor telemetry contract.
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
      // uidA (Nick) = member + viewer; uidB (Katya), uidC (Olga), uidD (NV) = members only
      await set(ref(db, "family/config/members"), {
        uidA: true,
        uidB: true,
        uidC: true,
        uidD: true,
      });
      await set(ref(db, "family/config/viewers"), { uidA: true });
      await set(ref(db, "family/config/peers"), {
        uidA: true,
        uidB: true,
        uidC: true,
        uidD: true,
      });
      await set(
        ref(db, "family/live/uidA/phone_a"),
        livePayload("uidA", "phone_a", "phone", 80, { owner: "ник", badge: "Н", badgeColor: -13137187 }),
      );
      await set(
        ref(db, "family/live/uidB/phone_b"),
        livePayload("uidB", "phone_b", "phone", 70, { owner: "катя", badge: "К", badgeColor: -2862210 }),
      );
      await set(
        ref(db, "family/live/uidC/phone_c"),
        livePayload("uidC", "phone_c", "phone", 65, { owner: "ольга", badge: "О", badgeColor: -14836107 }),
      );
      await set(
        ref(db, "family/live/uidD/phone_d"),
        livePayload("uidD", "phone_d", "phone", 60, { owner: "нв", badge: "НВ", badgeColor: -1073113 }),
      );
      await set(ref(db, "s/uidA/secret"), { note: "private" });
      await set(ref(db, "s/uidB/secret"), { note: "private" });
    });

    const a = env.authenticatedContext("uidA"); // viewer
    const b = env.authenticatedContext("uidB"); // member only
    const c = env.authenticatedContext("uidC"); // member only
    const d = env.authenticatedContext("uidD"); // member only
    const stranger = env.authenticatedContext("uidX");

    // Viewer reads own & member flags, own viewer flag, peers, and all members' live
    await assertSucceeds(get(ref(a.database(), "family/config/members/uidA")));
    await assertSucceeds(get(ref(a.database(), "family/config/members/uidB")));
    await assertSucceeds(get(ref(a.database(), "family/config/viewers/uidA")));
    await assertSucceeds(get(ref(a.database(), "family/config/peers")));
    await assertSucceeds(get(ref(a.database(), "family/live/uidA")));
    await assertSucceeds(get(ref(a.database(), "family/live/uidB")));
    await assertSucceeds(get(ref(a.database(), "family/live/uidC")));
    await assertSucceeds(get(ref(a.database(), "family/live/uidD")));

    // Parent lists and foreign viewer flags remain closed even for viewer
    await assertFails(get(ref(a.database(), "family/config/members")));
    await assertFails(get(ref(a.database(), "family/config/viewers")));
    await assertFails(get(ref(a.database(), "family/config/viewers/uidB")));
    await assertFails(get(ref(a.database(), "family/live")));

    // Non-viewer members (Katya, Olga, NV): own membership/viewer/live OK; foreign & peers DENIED
    await assertSucceeds(get(ref(b.database(), "family/config/members/uidB")));
    await assertSucceeds(get(ref(b.database(), "family/config/viewers/uidB")));
    await assertSucceeds(get(ref(b.database(), "family/live/uidB")));
    await assertFails(get(ref(b.database(), "family/config/members/uidA")));
    await assertFails(get(ref(b.database(), "family/config/peers")));
    await assertFails(get(ref(b.database(), "family/live/uidA")));
    await assertFails(get(ref(b.database(), "family/live/uidC")));
    await assertFails(get(ref(c.database(), "family/live/uidD")));
    await assertFails(get(ref(d.database(), "family/live/uidA")));

    // Stranger denied everywhere
    await assertFails(get(ref(stranger.database(), "family/config/members/uidA")));
    await assertFails(get(ref(stranger.database(), "family/config/viewers/uidA")));
    await assertFails(get(ref(stranger.database(), "family/config/peers")));
    await assertFails(get(ref(stranger.database(), "family/live/uidA")));
    await assertFails(get(ref(stranger.database(), "family/live/uidB")));

    // /s isolation
    await assertSucceeds(get(ref(a.database(), "s/uidA")));
    await assertFails(get(ref(a.database(), "s/uidB")));
    await assertFails(get(ref(b.database(), "s/uidA")));

    // Write own live (with 1- and 2-char badges & color); reject foreign live write
    await assertSucceeds(
      set(
        ref(b.database(), "family/live/uidB/watch_b"),
        livePayload("uidB", "watch_b", "watch", 55, { owner: "катя", badge: "К", badgeColor: -2862210 }),
      ),
    );
    await assertSucceeds(
      set(
        ref(d.database(), "family/live/uidD/watch_d"),
        livePayload("uidD", "watch_d", "watch", 50, { owner: "нв", badge: "НВ", badgeColor: -1073113 }),
      ),
    );
    await assertFails(
      set(
        ref(b.database(), "family/live/uidA/hack"),
        livePayload("uidA", "hack", "phone", 1),
      ),
    );

    // Telemetry contract: kind / pct / badge / extra fields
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
        ref(b.database(), "family/live/uidB/badbadge_empty"),
        livePayload("uidB", "badbadge_empty", "phone", 50, { badge: "" }),
      ),
    );
    await assertFails(
      set(
        ref(b.database(), "family/live/uidB/badbadge_long"),
        livePayload("uidB", "badbadge_long", "phone", 50, { badge: "ABCDE" }),
      ),
    );
    await assertFails(
      set(
        ref(b.database(), "family/live/uidB/extra"),
        livePayload("uidB", "extra", "phone", 10, { history: [1, 2] }),
      ),
    );
    await assertFails(
      set(
        ref(b.database(), "family/live/uidB/arb"),
        livePayload("uidB", "arb", "phone", 10, { foo: "bar" }),
      ),
    );
    await assertFails(set(ref(a.database(), "family/config/members/uidX"), true));
    await assertFails(set(ref(a.database(), "family/config/viewers/uidX"), true));
    await assertFails(set(ref(a.database(), "family/config/peers/uidX"), true));

    // Removed member: Admin atomic delete members+peers+live; leftover live unreadable even for viewer
    await env.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.database();
      await update(ref(db), {
        "family/config/members/uidB": null,
        "family/config/peers/uidB": null,
        "family/live/uidB": null,
      });
      await set(
        ref(db, "family/live/uidB/phone_b"),
        livePayload("uidB", "phone_b", "phone", 70),
      );
    });
    await assertFails(get(ref(a.database(), "family/live/uidB")));
    await assertSucceeds(get(ref(a.database(), "family/live/uidA")));

    console.log("family_rules_test: PASS (one-way viewers + H/K/O/HB badges)");
  } finally {
    await env.cleanup();
  }
}

main().catch((err) => {
  console.error("family_rules_test: FAIL", err);
  process.exit(1);
});
