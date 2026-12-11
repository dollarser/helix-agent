# Bug Fix: Interrupted turns displayed an unactionable approval wait

Status: fixed
Date: 2026-09-07
Related HXA: HXA-102
Affected modules: app chat timeline and recovery device tests

## Problem

After main-process death while awaiting approval, recovery terminalized the Turn as INTERRUPTED, but the persisted tool timeline still displayed Awaiting approval. Approval cards exist only in live memory, so the reopened session offered no corresponding approval action.

## Impact

The historical tool row suggested that the user should approve a call whose dispatcher no longer existed. The interrupted Turn and its tool row gave conflicting status information.

## Root cause

ChatService.toolTimelineFor derived its persisted state label solely from tool_calls.state. Recovery deliberately preserves undecided approvals and AWAITING_APPROVAL calls as historical facts; the display did not account for the owning Turn being INTERRUPTED.

## Fix and invariants

For an INTERRUPTED Turn with an AWAITING_APPROVAL call, the historical timeline now uses the existing localized Interrupted label. All other states keep their existing mapping. No approval decision, proof, ToolCall state, budget, recovery action or database schema is changed. The application does not reconstruct a runnable dispatcher or imply that approval resumes a terminated Turn.

## Alternatives considered

Changing the stored call to DENIED would invent a user decision. Recreating an approval card would imply a live execution path that does not exist. Keeping Awaiting approval with no action leaves the user stranded. The display therefore reflects the enclosing interrupted execution while retaining the underlying record.

## Regression verification

`JavascriptProcessKillDeviceTest` kills the process during approval wait and opens the recovered production session. Check the interrupted label and absent live card against AWAITING_APPROVAL in storage, deny through the service and restart. `ApprovalFlowDeviceTest` checks profile switching, denial without another prompt and stop while pending.

## Residual risk

This is a historical status-display correction. It does not implement approving or continuing interrupted calls, nor does it close the remaining HXA-102 backend matrix or physical/soak gates. Prior broader evaluation snapshots used the previous production APK and remain labeled as such.

## Related records

- [Main verification](../evidence/development/main-merged-verification.md)
- [Historical follow-up](../evidence/development/main-optimization-todo.md)
- [HXA-102](../completion-records/HXA-102.md)
