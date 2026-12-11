# Bug Fix: Room v1→v2 migration used unsupported `RENAME COLUMN` on the tested API 29 runtime

Status: fixed
Date: 2026-09-03
Related HXA: HXA-034, HXA-048
Affected modules: `core:storage`

Historical scope: this records the 2026-09-03 migration candidate. Current development uses the version-1 baseline and no legacy migration chain; see [storage encoding](../adr/platform/003-storage-encoding.md). The old migration and its tests below are historical evidence, not instructions to restore them.

## Problem

`HelixDatabase.MIGRATION_1_2` (introduced by HXA-034) renamed `approvals.argsHash` to
`approvals.bindingHash` with:

```sql
ALTER TABLE approvals RENAME COLUMN argsHash TO bindingHash
```

The tested API 29 runtime rejected this `ALTER TABLE ... RENAME COLUMN` statement.
The project's `minSdk` at this checkpoint was **29** (`build.gradle.kts`, `app/build.gradle.kts`);
this device result does not establish one SQLite version for every Android API/OEM build.
On an API 29 (Android 10) device the v1→v2 upgrade throws
`android.database.sqlite.SQLiteException: near "COLUMN": syntax error` and the app crashes
on launch for any existing user still on Room schema v1.

## Impact

Any real Android 10 (API 29) user whose on-disk database is still schema v1 hits a fatal
upgrade crash at app launch — the database cannot be opened, so the app is unusable until the
database is repaired or the faulty migration is replaced. Wiping would lose data, but the
recorded launch failure itself does not prove deletion or authorize a wipe. This is a production
availability defect, not test-only.

## Root cause

The migration was written against the newest SQLite the author's test device exposed. Room
does not enforce a minimum SQLite level for `Migration.execSQL`; the statement is passed
verbatim to the platform `SQLiteConnection`. `RENAME COLUMN` is a 3.25 feature, and
`ALTER TABLE ... ADD COLUMN` (the other statement in the same migration) is fine on 3.22 —
so only the column-rename form was incompatible. No JVM/Robolectric test could catch it: the
JVM `:core:storage:test` suite does not execute the migration, and the only migration test
before HXA-048 ran on the API 36 emulator (newer SQLite), where the statement is valid.

## Fix and invariants

`MIGRATION_1_2` now performs a copy-and-swap that works on SQLite 3.22 (API 29):

1. `CREATE TABLE approvals_new (…)`: the full canonical v2 `approvals` DDL, but with the
   column named `bindingHash` (instead of `argsHash`) and `expiresAt INTEGER NOT NULL` —
   byte-identical to what Room generates for the v2 `ApprovalEntity`.
2. `INSERT INTO approvals_new (…, bindingHash, …, expiresAt) SELECT …, argsHash, …, 0
   FROM approvals` — copies every row, renaming the hash column and writing `expiresAt = 0`
   (fail closed: a v1 approval can never mint or consume a proof after migration).
3. `DROP TABLE approvals` — also drops the old table's indexes.
4. `ALTER TABLE approvals_new RENAME TO approvals` — a plain **table** rename, supported on
   every SQLite version (unlike a column rename).
5. `CREATE UNIQUE INDEX index_approvals_toolCallId ON approvals (toolCallId)` — recreates the
   unique index that step 3 removed.

Invariants that must keep holding:

- The resulting `approvals` table is the canonical Room v2 DDL (primary key `id`, the
  `toolCallId → tool_calls` FK with `ON DELETE CASCADE`, the unique
  `index_approvals_toolCallId`, `bindingHash NOT NULL`, `expiresAt INTEGER NOT NULL`).
- `argsHash → bindingHash` is the only column-identity change; every other column and all
  row values are preserved verbatim, and every migrated row is permanently expired
  (`expiresAt = 0`).
- SQL used on supported devices must be verified against their actual SQLite capabilities.
  This failure establishes the unsupported `ALTER TABLE … RENAME COLUMN` path on the tested
  API 29 runtime; it does not establish that partial indexes are SQLite 3.25-only.

## Alternatives considered

**Bump `minSdk` to 30.** Rejected: drops the supported Android 10 target and does not repair
the existing broken on-device databases already shipped; the crash still hits any v1 user who
is on Android 10.

**Feature-detect the SQLite version and branch.** Rejected: more code for no benefit — the
copy-and-swap is correct on every SQLite ≥ 3.22, so a single path serves all supported
devices without a runtime version check.

**Keep `RENAME COLUMN` but ship a higher SQLite via `sqlite-android`/desugaring.** Rejected:
adds a native dependency and a large supply-chain surface for a one-time column rename; the
copy-and-swap removes the need entirely.

## Regression verification

Run `ProductionMigrationDeviceTest` through the production builder on API 29 to exercise the platform SQLite version. Check that the migrated row retains its decision and is permanently expired. `RoomMigrationFixtureTest.v1ToV2MigrationRenamesBindingHashAndExpiresLegacyApprovals` checks the `bindingHash` column, row expiry and unique index after copy-and-swap.

- `./gradlew :app:connectedConsumerDebugAndroidTest`

## Residual risk

SQLite capabilities vary by Android runtime and OEM build. Separate API 29 issues involve an unguarded `POST_NOTIFICATIONS` grant and [missing Java APIs](2026-09-03-jvm-stdlib-calls-missing-on-api29.md) in the file screen.

## Related records

- [HXA-034 完成记录](../completion-records/HXA-034.md)（引入 `MIGRATION_1_2`）
- [HXA-048 完成记录](../completion-records/HXA-048.md)（设备验证发现本缺陷）
- `core/storage/src/main/kotlin/com/hilex/core/storage/HelixDatabase.kt`（`MIGRATION_1_2`）
- `app/src/androidTest/kotlin/com/hilex/app/ProductionMigrationDeviceTest.kt`（生产入口迁移回归）
- `core/storage/src/androidTest/kotlin/com/hilex/core/storage/RoomMigrationFixtureTest.kt`（`v1ToV2MigrationRenamesBindingHashAndExpiresLegacyApprovals`）
