# Bug Fix: PRoot failures after submission claimed zero side effects

Status: fixed
Date: 2026-09-07
Related HXA: HXA-102
Affected modules: developer PRoot tool and device tests

## Problem

ProductionLinuxExecutor used the same sideEffectFree=true failure helper before and after submission. Accepted guest execution, unknown wait outcomes and output verification/import failures were therefore reported as confirmed zero-effect attempts.

## Impact

The framework uses sideEffectFree as an executor guarantee for bounded technical retry eligibility. An executed or uncertain Job must not carry that guarantee. Submit DEAD_OBJECT and malformed reply outcomes can also occur after the Runtime accepted the Job.

## Root cause

The failure helper hard-coded true; runJob did not distinguish admission failures from post-submission execution and verification failures. SubmitOutcome.Unavailable combines connection failures and ambiguous transaction replies.

## Fix and invariants

All failures after acceptance now explicitly set sideEffectFree=false. Unknown wait outcomes additionally set requiresReview=true. Submit DEAD_OBJECT and PROTOCOL_MISMATCH also carry false/true and an unknown-submission message, because those causes can arise after transact; no claim that nothing was submitted remains on those paths. Known non-success terminal records remain ordinary failures with sideEffectFree=false. Proven admission refusals retain their existing zero-effect behavior. No automatic resubmission is added, and successful execution/import is unchanged.

## Alternatives considered

Leaving the flag true because the guest is isolated confuses isolation with proof of no execution effects. Marking every failure uncertain would misrepresent known terminal records and pre-admission failures. The fix distinguishes these phases explicitly.

## Regression verification

`LinuxRunToolE2eDeviceTest` runs a guest command that writes a file then exits 3. Check the failure, `sideEffectFree=false` and `requiresReview=false`, alongside normal output import, environment refusal and Standard target denial.

## Residual risk

The production executor still lacks a durable pre-submit ToolCall-to-Job association; currently IDs are only included in successful output audit metadata. That is a separate remaining HXA-102 repair, essential for locating the original Job after main-process death. This fix does not claim full Goal/PRoot recovery closure or refresh all previous APK-level matrices.

## Related records

- [Historical follow-up](../evidence/development/main-optimization-todo.md)
- [HXA-102](../completion-records/HXA-102.md)
