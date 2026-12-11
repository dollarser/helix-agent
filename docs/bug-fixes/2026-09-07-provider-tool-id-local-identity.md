# Bug Fix: Reused Provider tool IDs collided with local execution rows

Status: fixed
Date: 2026-09-07
Related HXA: HXA-102
Affected modules: app chat production and tests

## Problem

A Provider returned `fixture-call` in two independent Turns. The second execution failed with `SQLiteConstraintException: UNIQUE constraint failed: tool_calls.id`, leaving the Turn FAILED/INTERNAL.

## Impact

A protocol identifier supplied by an external Provider acted as the global database primary key and approval/result correlation. Independent calls could collide before dispatch. Merely making test fixture IDs unique hid the product failure.

## Root cause

ChatService used the buffered Provider tool ID directly for the local scheduler, ToolCall row primary key, approval binding and audit. Provider streaming validation rejected duplicates within one response but could not establish global uniqueness across responses or sessions. The API 29 system log and a snapshot of the synthetic fixture captured the collision.

## Fix and invariants

Each completed tool round now allocates application-generated local IDs before beginning the batch. The local IDs flow through normal dispatch, rejection, budget reservation, approval, result storage and recovery. The persisted assistant TOOL_CALLS envelope retains the original protocol `id` and adds its `localId` mapping. Model-visible history reads the original `id`; settled results map back by local identity before model backfill, preserving original order and protocol correlation. Existing history without localId remains readable; no schema migration or authority change is needed.

LocalToolCallBatch rejects invalid local IDs and cannot resolve an ID from another batch. Provider duplicate validation within a single response remains unchanged. A new round receives fresh local identities even when the Provider repeats its protocol ID.

## Alternatives considered

A new random database primary key alone would leave approvals, results and audit correlated by the ambiguous remote ID. Prefixing by Turn would still collide across model rounds within the same Turn. Rewriting the Provider ID in model-visible history would lose the original protocol association. Deleting previous rows or rejecting all reused Provider IDs would avoid neither the underlying authority separation nor the intended usable behavior.

## Regression verification

Keep a colliding `fixture-call` in the database and reuse the same Provider ID in independent scripted MCP requests. Check actual execution, consumed approval, SIGKILL/socket EOF and repeated startup without replay. Resolve persisted `id` to `localId` before checking that the first call completed, the second was budget-rejected, both results are durable and exactly one tool was charged.

## Residual risk

Malformed names and arguments fail earlier in protocol/history validation. Exercise normal completion/backfill, valid unknown-tool rejection and repeated rounds in the same Turn separately.

## Related records

- [Main verification](../evidence/development/main-merged-verification.md)
- [Historical follow-up](../evidence/development/main-optimization-todo.md)
- [HXA-102](../completion-records/HXA-102.md)
