# Android documentation status

Atlas RF is in development. The source in `android/app/build.gradle.kts` declares
`0.7.0-preview`. It is intended for professional evaluation and improvement in
a controlled environment. See the [Android README](../README.md) for the debug
build risk and the current project description.

The phase, feature, device, security, and dependency reports in this directory
record specific builds and review runs. Their test counts, permissions, device
state, advisory results, and release holds are historical evidence. They do
not establish that the current checkout or a newly built APK has passed the
same checks. Consult the source and repeat the relevant tests for a new handoff.

In particular:

- [Migration report](MIGRATION_REPORT.md) and [Phase 7 integration](PHASE7_INTEGRATION.md)
  describe an earlier checkout before the Python and Rust source was present.
- [November 1 security review](SECURITY_REVIEW_2026-11-01.md) describes an
  earlier manifest and telemetry database. The current manifest declares
  `INTERNET` and an exported HCE service protected by `BIND_NFC_SERVICE`; the
  current telemetry repository uses SQLCipher.
- [Usable preview](USABLE_PREVIEW.md) describes a `0.6.1-preview` installation.
  The [Phase 8 validation](PHASE8_VALIDATION.md) records a November 1 build
  and device run. Neither validates a new APK.
- [Dependency advisory report](DEPENDENCY_ADVISORY_REPORT.md) records the
  November 28 resolved graph and OSV response. Advisory status can change.
- [Threat model and assurance matrix](THREAT_MODEL_AND_INVARIANTS.md) records
  checks last reported on November 28; its control statuses need fresh
  verification against the build under review.

The [release and migration guide](RELEASE_AND_MIGRATION_GUIDE.md) describes the
verification steps for a release candidate. Its commands and requirements are
guidance, not evidence that a candidate passed them.
