# ADR 0003: Content-addressed measurement rows

Status: accepted · Applies to: `telemetry/TelemetryNormalizer.kt`, `telemetry/TelemetryDatabase.kt`, `ui/SessionSave.kt`

## Context

A session's observations stay in memory until the person saves them. People save more than
once, for example during a long session and again at the end. Tracking "what has already
been saved" with cursors or flags is fragile: a crash between the insert and the flag update
leaves either duplicates or gaps.

## Decision

- Each measurement row's primary key is a SHA-256 hash of a JSON array of its stable fields:
  the process's boot identifier, the radio, the source's own identifiers (address, BSSID,
  cell identity, tag ID), the source timestamp, and the metric name.
- Rows are inserted with `OnConflictStrategy.IGNORE`. A row that already exists returns -1 and
  is skipped. The save returns the number of rows actually inserted, and History shows it as
  "Save finished: N new records processed".
- Saving always writes the whole session buffer. Idempotency comes from the key, not from
  remembering what was saved. Per-radio "saved through" markers only drive the "not saved yet"
  hint on each radio card.
- The boot identifier is a random UUID per app process. Elapsed-realtime timestamps are only
  comparable within one boot identifier, and the schema says so.

## Consequences

- Saving twice is safe. On the Pixel with every radio idle, a second save inserted 0 rows.
- A crash between saves loses nothing that was already committed and duplicates nothing on retry.
- Two identical readings from different processes get different keys. That is acceptable,
  because session buffers live in memory and do not survive a process restart.

## Verified by

- `CellularPhysicalInstrumentedTest.realCellularReportsAndCleanup` (storage opt-in): a second
  save must report 0 new records and leave the stored row count unchanged.
- `TelemetryStorageInstrumentedTest.roomReopenPreservesNullableValuesAndDeduplicates`
- `TelemetryStorageInstrumentedTest.failedTransactionDoesNotLeavePartiallySavedBatch`

See [the November 30 investigation](../investigations/2026-11-30-lock-bytes-and-repeat-save.md)
for why an earlier version of the cellular check failed even though this design was working.
