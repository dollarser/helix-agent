# HXA-295 B/C cross-session acceptance — 2026-11-12

## Scope

Controlled cross-session list/status/history/search/read and metadata management; explicit empty-session creation; explicit Queue and exact-Turn Steer. The existing Room input queue and Engine own execution. Source identity is persisted and rendered as MODEL_DELEGATION, never promoted to user Goal, Skill activation or approval. The owner selected execution under the target's normal current permissions rather than source/target intersection. Directed grants remain required to send; target history and metadata scopes remain separate. Existing explicit onward grants work, but persisted bounded ancestry rejects delegation cycles and no automatic forwarding is introduced.

Storage fixtures allocate tool-call ordinals through the repository allocator to avoid collisions between synthetic calls.
