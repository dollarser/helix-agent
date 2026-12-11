# Bug Fix: Lost PRoot acknowledgement response hid a verified local result

Status: fixed
Date: 2026-09-07
Related HXA: HXA-102
Affected modules: PRoot result recovery coordinator

## Problem

ProotResultRecovery let RemoteException from acknowledgement escape after the archive was already durably saved and read back.

## Impact

The UI mapped the exception to unavailable output even though the private verified archive was intact.

## Root cause

Normal execution already separated persistence from acknowledgement availability, but the interrupted-result recovery path did not.

## Fix and invariants

A RemoteException during ACK now returns the verified local archive with acknowledged=false. A non-null receipt must match the original terminalCommit and contain its reconciliation timestamp. Other failures remain errors. Explicit coordinator recovery can revalidate the local archive against the original queried record and retry acknowledgement without fetching the archive again. Local-only reading still performs no Runtime operations and never changes the Turn or replays a command.

## Alternatives considered

Treating ACK response loss as confirmed cleanup would fabricate a receipt. Dropping local data or retrying execution would discard evidence or duplicate effects. Returning an unavailable result conflates valid local bytes with remote cleanup availability.

## Regression verification

Simulate loss of the ACK response after Runtime acknowledgement. Query the same terminal record and receipt timestamp. Check the initial unacknowledged local state, local-only read, explicit retry, unchanged hash, single fetch and artifact, and unchanged INTERRUPTED Turn.

## Residual risk

The lost-response callback is injected; it is not a real Binder process-kill test at that boundary. Coordinator retry is covered, but the product's pending receipt visibility and explicit retry entry remain open. The existing view action prefers local-only data, so this change does not claim automatic cleanup retry.

## Related records

- [Recovery gap](../evidence/development/proot-result-durable-recovery-gap.md)
- [Output failure review](2026-09-07-proot-output-failure-missing-review-recovery.md)
- [Runtime lifecycle](../adr/runtime/001-execution-domains.md)
