# Bug Fix: File write failure incorrectly denied an already published effect

Status: fixed
Date: 2026-09-07
Related HXA: HXA-102
Affected modules: tools/files; tools/framework documentation

## Problem

The write executor described every IOException as a write that was not performed. WorkspaceArtifactStore can throw after atomic publication while checking quota usage, probing content or recording metadata.

## Impact

An existing target may already contain the requested bytes. Reporting no write could mislead recovery and retry decisions.

## Root cause

One catch covered both admission and post-publication I/O without tracking the publication boundary.

## Fix and invariants

An unclassified IOException now requires review and asks the caller to verify the target before retrying. It remains sideEffectFree=false and never exposes the raw exception. Known precondition and quota rejection handling is unchanged. An internal publisher injection seam delegates to the existing store implementation in production.

## Alternatives considered

Treating every IOException as a confirmed pre-publication failure repeats the defect. Automatically repeating the write cannot resolve uncertainty about metadata or intervening target changes. The bounded correction preserves unknown effects explicitly.

## Regression verification

Publish through the real store and inject IOException after publication. Check published bytes, `requiresReview=true`, `sideEffectFree=false` and absence of a false no-write statement or private exception text.

## Residual risk

The injected exception follows actual publication but is not a device SIGKILL or a naturally occurring metadata failure. File-write process-death phases and broader recovery/UI acceptance remain pending.

## Related records

- [Historical follow-up](../evidence/development/main-optimization-todo.md)
- [HXA-102](../completion-records/HXA-102.md)
