# Bug Fix: CLI unacknowledged evidence had no expiry marker

Status: fixed
Date: 2026-09-07
Related HXA: HXA-102
Affected modules: CLI journal, result protocol, subscription recovery UI

## Problem

Unacknowledged terminal CLI results retained payloads indefinitely. ADR-RUNTIME-001 requires a thirty-day evidence limit followed by an evidence-expired marker, while prohibiting replay.

## Impact

Old request and output bytes accumulated without an explicit expired state. Deleting the entire record would lose original Job identity and make recovery ambiguous.

## Root cause

The journal previously implemented terminal and reconciliation state only. Neither maintenance nor the main App had a distinct evidence-expired outcome.

## Fix and invariants

Maintenance at startup, admission, query and result retrieval persists EVIDENCE_EXPIRED before deleting payloads and temporary payload files. It keeps the Job ID, request hash and terminal timestamp, clears model/output success proof, and never creates an acknowledgement receipt. Failed deletion propagates; subsequent maintenance retries from the durable marker. Active and not-yet-expired records are protected, including clock rollback. Existing marker identity prevents duplicate execution and remains counted against journal capacity.

The bounded record codec carries the state to the main App, whose explicit recovery query displays an expired-result explanation. An existing verified local artifact remains independently readable. No task is completed, resumed or resubmitted by expiry. Legacy reconciliation cannot overwrite the marker with an acknowledgement. An older decoder cannot interpret the new state and fails closed rather than treating it as success.

## Alternatives considered

Deleting the complete directory loses identity. Acknowledging unread evidence fabricates receipt. A permanent maintenance service would violate cold-binding expectations; maintenance occurs only on existing Runtime work paths.

## Regression verification

Test expiry across codec round-trip and reopen, duplicate non-execution, clock rollback, the expiry boundary and cleanup after failed deletion. Kill the owner after fetching and after local persistence. Query via production Binder and check the expiry marker, absence of events, INTERRUPTED state, and that HELIX_OK is displayed only from the local copy. Inspect the journal for `record.json` and repeat with unexpired evidence as a control.

## Residual risk

The expiry interval was accelerated by aging only the owned synthetic Job metadata, not by waiting thirty-one days or changing the system clock. The device fixture uses seeded call ownership and production UI, not a complete Goal execution. An entirely protected-marker journal still refuses new admission; it does not silently forget Job identity. Physical devices and long soak remain outside this checkpoint.

## Related records

- [Runtime lifecycle](../adr/runtime/001-execution-domains.md)
- [Historical follow-up](../evidence/development/main-optimization-todo.md)
- [HXA-102](../completion-records/HXA-102.md)
