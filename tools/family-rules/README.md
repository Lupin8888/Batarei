# Family RTDB rules tests (emulator)

Draft `database.rules.json` only. **Do not deploy to production** until reviewed.

## Run

```bash
# from repo root
npm --prefix tools/family-rules install
npx --yes firebase-tools@13 emulators:exec --only database \
  "npm --prefix tools/family-rules test"
```

Requires Java (emulator JVM). Android SDK is **not** required for this suite.

`npm test` runs both:

1. `family_rules_test.mjs` — membership / allowlist / isolation
2. `family_live_ab_test.mjs` — synthetic uidA publish → uidB listen; cross-checks
   `app/src/test/resources/ab-live-fixture.json` (Kotlin Store→Pick→Slots path)

## Admin membership change (atomic)

When removing uid X, Admin SDK / Console multi-path update:

```
family/config/members/X = null
family/config/peers/X = null
family/live/X = null
```

Even if `live/X` is left behind, rules deny read while `members/X` is absent.
