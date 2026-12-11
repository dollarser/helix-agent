# Bug Fix: Reopened interrupted conversations appeared to still be sending

Status: fixed
Date: 2026-09-07
Related HXA: HXA-102
Affected modules: app chat screen state and recovery tests

## Problem

Opening a recovered INTERRUPTED Turn made ChatScreenState.isSending true even though no live model/tool coroutine existed. The PRoot recovery UI test queried and stopped the original Job successfully, then timed out waiting for this false sending state to clear.

## Impact

A historical interrupted Turn looked active, confusing action availability and status feedback. This was reproduced on API29 and API36, with the cleanup failure retained in proot-recovery-ui-emulator-*/ logs.

## Root cause

isSending was defined as not TurnState.isTerminal. INTERRUPTED is deliberately nonterminal in the core recovery state machine; that does not imply a currently running send.

## Fix and invariants

isSending now excludes INTERRUPTED explicitly. The core state machine and persistent Turn/Goal semantics remain unchanged. Live approval waits, running tools and cancellation still count as sending; terminal turns do not. Three JVM tests cover those distinctions.

## Alternatives considered

Changing INTERRUPTED to globally terminal would alter recovery semantics. Hiding the issue by closing the session before checking sending state would miss the product defect. The correction belongs to the screen's live-activity projection.

## Regression verification

After guest execution starts, kill the main process and reopen the production session. Check `isSending=false`, render the recovery component, query and stop through its buttons, then query again for the original Runtime Job's CANCELLED state. Restart again and compare identity and state.

## Residual risk

Recovery component clicks are device-tested; full navigation, screen layout and the broader final UI matrix remain separate. This correction does not automatically resume or complete an interrupted Goal.

## Related records

- [Historical follow-up](../evidence/development/main-optimization-todo.md)
- [HXA-102](../completion-records/HXA-102.md)
