# Investigation: post-lock bytes and repeated-save rows (2026-11-30)

Two on-device checks failed intermittently on the Pixel 10 Pro XL during the November 28
hardware runs. Both passed when their class ran alone in a fresh process. This note records
what was found, what changed, and what still needs a device run to confirm.

## 1. 122 bytes sent after App TX/Net Lock

**Symptom.** `AtlasFailClosedSecurityTest.pixelHttpHeaderAuditMidDnsLockAndLockedTransportZeroUidTx`
expects the app's kernel UID TX counter to stay at 0 after the lock engages. Twice it read
exactly **122 bytes**. Run alone in a fresh process it read 0.

**Evidence.**
- The only SSDP sender in the app, `NetOpsNetworkEngine.sendSsdpSearchInternal`, transmits one
  `M-SEARCH` request. Its payload is 94 bytes; with the 8-byte UDP header and 20-byte IPv4
  header that is 122 bytes, exactly the reading.
- The test that runs before it in the same class,
  `pixelNetOpsMidOperationLockHaltsSplitLatencyAndDiscoveryWithZeroPostLockUidTx`, starts
  mDNS/SSDP discovery and engages the lock from another thread 150 ms later.

**Cause.** The sender did "check the lock, then send" as two separate steps, and
`setAirGapMode(true)` recorded the TX baseline before its listeners closed in-flight sockets.
A send that passed its check could therefore leave after the baseline. Nothing made the check
and the send atomic.

**Fix.**
- `AtlasSecurityGuards.transmitGuarded` holds a read lock across the check and one short send.
  Enabling the lock takes the write lock before flipping the flag and recording the baseline,
  so an in-flight send finishes first (and counts as pre-lock), and every later send is refused.
  If the thread enabling the lock is itself inside a guarded send, it flips immediately instead
  of waiting, because a read lock cannot be upgraded and that send has already happened.
- The SSDP, Wake-on-LAN and NTP datagram sends now go through the gate. Blocking TCP connects
  are not wrapped: enabling the lock can run on the UI thread and must not wait on a connect.
- Instrumented tests now run through the AndroidX Test Orchestrator, one process per test, so
  one test's threads cannot send during the next test's measurement window.

**Tests.** `TransmitGateTest` covers: sends run while unlocked; sends are refused while locked;
enabling the lock waits for an in-flight send and refuses the next one; enabling the lock from
inside a guarded send does not deadlock.

**Still to confirm on the device.** Run the two tests back to back in one process at least 20
times with the gate in place, and through the orchestrator, and record 0 bytes each time.
`run-device-tests.ps1 -Class dev.paulinotech.atlas.AtlasFailClosedSecurityTest` covers the
orchestrated run.

## 2. Extra rows on the second save

**Symptom.** `CellularPhysicalInstrumentedTest.realCellularReportsAndCleanup` saves twice and
asserts the stored row count is unchanged. It reported, for example,
`expected:<396> but was:<504>`, even with Atlas force-stopped before the run.

**Evidence.**
- 396 was exactly the stored total left by the previous run. The value the test read "after
  the first save" was the total from before it.
- With every radio idle, saving twice through the UI inserted 0 rows ("Save finished: 0 new
  records processed").
- The repository returns the number of rows actually inserted. Duplicate keys are ignored by
  `OnConflictStrategy.IGNORE` (see [ADR 0003](../adr/0003-content-addressed-measurement-rows.md)).

**Cause.** A race in the test, not in the product. The test compared `TelemetryUiState.count`,
which is fed by a Room `Flow` that re-queries asynchronously after the transaction commits.
Read immediately after "Save finished", it could still hold the previous total, so the second
reading looked like growth.

**Fix.** The test now counts rows with a direct query (`dao.totalCount()`) before and after
each save, and asserts the second save's message reports 0 new records.

**Still to confirm on the device.** Run `CellularPhysicalInstrumentedTest` with
`atlas.cellularHardware` and `atlas.storageHardware` several times in a row.
