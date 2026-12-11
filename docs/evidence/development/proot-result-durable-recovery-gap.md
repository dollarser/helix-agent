# PRoot successful-result recovery gap

Status: closed
Date: 2026-09-08
Related HXA: HXA-102

## Closure scope

| Required item | Implementation and checks |
| --- | --- |
| Non-destructive original-result retrieval | Optional fetch protocol, bounded PFD, original execution/input/terminal identity checks; client/IPC JVM, Android protocol tests and real cross-UID fetch/ACK. |
| Durable private ownership before exact ACK | Session artifact registration and hash readback, rejection without ACK, cleanup failure/idempotence, local read with disabled Runtime. |
| Explicit result and confirmation UI | Production ChatScreen session selection, original call query/view/confirmation; normal and unresolved Goal paths preserve execution state/budget. |
| Failure and recovery boundaries | Missing/tampered/expired evidence, partial transfer, queued/dead owners, pre/post ACK App SIGKILL with repeated full-page recovery. |

## Initial source evidence before the dated implementation below

ProotJobRecovery checks the original execution/input binding and exposes query/stop. A successful terminal record only yields a status label. ProotJobClient exposes submit/query/cancel/reconcile; there is no result-fetch transaction. ProductionLinuxExecutor receives output through the PFD supplied at submission, validates its archive manifest, and optionally imports result.txt. Its randomly named per-call scratch directory is deleted in finally and is not part of the durable job binding. A process-killed scratch remnant is therefore not a supported recovery contract.

The Runtime retains output.zip in ProotJobStore. Its reconcile method writes reconciliation metadata and deletes non-record files; it does not establish that the App durably imported the archive. The existing query/stop matrix must not be described as successful-result import acceptance.

## Required closure within ADR-RUNTIME-001

1. Add bounded, original-identity, non-destructive archive retrieval. Verify the terminal record, execution/input binding and output manifest. Unknown or older protocol support must remain unavailable, without fallback to a destructive transaction or resubmission.
2. Persist verified bytes as a private session-owned artifact before an exact, idempotent acknowledgement. Include privacy deletion ownership and local readback when Runtime is unavailable. Deletion failure must not fabricate successful acknowledgement.
3. Expose explicit read-only result viewing from the interrupted call. Show stdout/stderr and verified artifact availability without running output code, completing the Goal, or automatically importing files into a user workspace. Any new workspace mutation must follow the existing Tool/Policy/Approval path.
4. Verify fetch/persist/ack process-kill boundaries, repeated recovery, missing/tampered archive, expiry and API29/36 production navigation. Distinguish seeded binding fixtures from complete Goal execution and real PRoot execution from synthetic archives.

## Initial correction

Expired terminal records previously reached the SUCCEEDED UI branch. The status mapper now prioritizes evidenceExpired and disables stop for that terminal record. This correction does not implement archive retrieval. Validation and remaining boundaries are recorded in HXA-102 and the main verification report.

## Related records

- [Runtime lifecycle](../../adr/runtime/001-execution-domains.md)

- [HXA-102](../../completion-records/HXA-102.md)
