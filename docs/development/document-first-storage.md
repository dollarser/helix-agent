# Document-first storage

This page describes storage ownership, publication, recovery and the checks for each access path. Device and development authority follows [AGENTS.md](../../AGENTS.md).

## Authority and inventory

| Category | Current authority | Target / reason |
| --- | --- | --- |
| Notes, reviewed knowledge, collected text | Shared Markdown documents; no Room body | Shared Markdown; one authoritative body, rebuildable catalog/search |
| Imported originals and attachments | Shared original-format files | Original format in app-owned MediaStore Files in Documents; temporary incoming URI grants must still be materialized |
| Memory | private Markdown (`MarkdownMemoryStore`) | Retain private scoped Markdown; settings and access grants remain private |
| Agent plan content | private canonical JSON; Room approval snapshot and lifecycle | File owns proposed content; approval captures immutable reviewed content and execution binding transactionally |
| Workspace code, documents and artifacts | existing native/SAF workspace files | Keep originals in place; no mandatory archive or new copy authority |
| Conversations and frozen reference evidence | transactional session/input/message records | Keep durable history and exact historical content; external document edits never rewrite a sent input |
| Turn, execution, Goal runs, queue, approvals, audit | Room | Keep transactions, original-call identity, bounded recovery and truthful UNKNOWN; these are not editable user notes |
| Reminders and scheduled dispatch | Room | Keep persistent scheduling/claim state; a document must not mint an alarm or authorization |
| Account tokens, provider secrets, grant registry, runtime control | private secure/platform storage | Never shared documents or automatic model context |
| Runtime binaries/models/caches | app-managed files | Not user knowledge; keep executable and download integrity boundaries |

## Shared workspace contract

Document-first and public placement are independent. Owner's final decision fixes knowledge, notes, imported originals and attachments to shared storage. There is no location-mode setting, sensitivity classifier or per-save privacy question. App-owned MediaStore Files under Documents avoids a first-use directory dialog. Credentials, Agent memory, conversations, historical evidence, approvals and execution facts remain private. Adopting existing external documents or a whole folder uses existing SAF and persisted grant verification only when needed. Public placement does not grant Agent access or upload permission. Never derive a POSIX path from a URI or request all-files permission. A failed shared save must not silently retarget to a private content store.

Open content remains externally editable. Reads recheck live access and content; writes require the previously observed content hash and preserve conflicting content. Renames and deletion must be reflected by catalog rebuild. MediaStore replacement stages a pending row, verifies bytes and persists a private publication receipt before exposing the new row and removing an unchanged prior row. Recovery reconciles that original operation; changed content is retained rather than overwritten. Neither MediaStore nor SAF promises cross-app compare-and-swap or filesystem-level replacement atomicity. Private staging/receipts are operational state, not a second content authority. New files use `Documents/Hilex/library/` and existing owned files can also be read from `Documents/Helix/library/` with no package subdirectory. Queries still require the current OS owner package; a common directory does not authorize taking over another channel's files. Reinstall does not confer ownership of previous rows; no automatic old-database import or file adoption.

## Original execution order and acceptance

1. Establish fixed shared document IO for ordinary user content and private open-file history. Reuse existing SAF only for existing document/folder adoption; test cancellation, revocation, conflict, provider failure and interrupted publication.
2. Replace knowledge content authority and import/original handling; rebuild catalog/search from documents. Preserve ordinary note save, extraction state, frozen references and answer-save idempotency. Remove replaced body tables/readers, not user files. No silent import of old databases.
3. Verify existing private Markdown Memory already meets this boundary, retaining scope, sensitive-content guard and model access policy. Do not move it to public storage or change the content-selection strategy merely for uniformity.
4. Separate editable plan documents from immutable approval/execution facts; add and test a real decoder before making a plan file authoritative. No change to Goal/approval eligibility from external file edits.
5. Audit remaining persistence and obsolete paths; run both-channel Debug and document/dependency checks. Device directory authorization remains a user operation. Existing phone crash acceptance is still pending connection/unlock and is not established by this refactor.

## Storage and indexing

- Shared `MediaStoreDocuments` + private historical `PrivateDocumentStorage` are wired into `KnowledgeStore`; sources/notes and their frozen source links use Markdown documents, answers and conversation provenance use private records. Room knowledge tables/DAOs and their schema fixture have been replaced, not retained as an alternate body authority. Import/extraction/original viewing use shared resource references, not FileProvider guesses at private paths.
- Catalog/search are bounded file projections. Resource ID, title/file name and observed content hash remain distinct. Existing `knowledge_read/search` read these files under the unchanged default-off user authority; this is not yet general-purpose model file-write access or terminal mounting of MediaStore.
- Memory remains private Markdown by verified current composition. Plan content and approval records have separate owners. General file-tool write access requires an actual separately authorized workspace rather than treating a MediaStore URI as a path. Explicit library restore is now implemented as described below; actual OS selection/reinstall acceptance remains separate. Daily emulator/phone and old databases/files have not been cleared or migrated.

## Platform evidence

[Android shared document access](https://developer.android.com/training/data-storage/shared/documents-files): the picker grants a selected URI tree without broad storage permissions; persisted access can be lost after move/deletion, and provider flags determine supported operations. [MediaStore](https://developer.android.com/training/data-storage/shared/media) supports app-owned shared output without adopting arbitrary existing documents. Neither URI is universally a POSIX path. Public storage is not an absolute confidentiality guarantee, and uninstall/reinstall does not imply ownership of previous MediaStore rows.

## Plan content and approval evidence

`PlanRepository` publishes private open JSON under the storage instance's private plan directory. `PlanArtifact.parse` uses the existing strict domain codec with known-vector, round-trip and malformed-shape tests. The Room `plans` row retains the title index, exact content revision/hash, state and approval evidence; `plan_steps` and duplicate editable body columns are removed. Content revisions remain real revisions, not bumped internal format versions.

Unapproved content changed or deleted outside the repository cannot be silently approved. Approval reads and verifies the identified content, then records its immutable canonical snapshot in the same transaction as the review state/audit. A conditional READY transition rejects a competing review. Execution and restart resolve the approved snapshot, never newly edited content; existing APPROVED→EXECUTING claim/Goal transaction remains unchanged. Failed/rolled-back plan insertion may leave an unapproved document; it never mints execution eligibility. Reconciliation can accept only that exact ID/body, not a changed orphan. Referenced plan deletion refuses before deleting its content.

The existing authorized SAF workspace path already implements scoped file read/write and native glob/grep through `BoundDocumentBackend`/`SafManualFileBackend`; no MediaStore URI was turned into a terminal path. To use general file tools on a shared library folder, the user must explicitly select and authorize that folder through the existing workspace UI. Public placement alone supplies no grant. Normal library saves and `knowledge_read/search` do not require that picker.

Ordinary artifacts in an existing authorized native/SAF workspace stay at their original location, as explicitly required; this change does not copy whole workspaces or export all runtime files into Downloads. Agent memory already uses private Markdown; conversations, frozen input snapshots, approvals, queues, execution/audit and scheduling remain private transactional facts for their existing consistency guarantees. Credentials remain secure private storage. Runtime executables/models retain integrity-controlled app-managed storage. No compatibility reader, version bump or device-data deletion was added.

## Bounded delivery audit

| Content | Implemented location / authority | Remaining boundary |
| --- | --- | --- |
| Knowledge and notes | Shared `Documents/Hilex/library/notes/<id>.md`; Markdown body plus current metadata comment | No old Room reader/import; no automatic old-library adoption |
| Collected material | Shared `library/sources/<id>.md`, keeping raw text, extracted text, summary and processing state distinct | File projection is bounded; not a large-catalog performance guarantee |
| Imported originals and material attachments | Shared `library/originals/<source-id>/`, original bytes/type, referenced from source metadata | This does not publish private conversation attachment staging/history |
| Conflicting pending saves | Private publication receipts; explicit recovery saves a new shared note and retains proposed file in shared `library/recovered/` | Dismiss does not save, overwrite or delete |
| Agent memory | Existing private `files/memory/` Markdown, unchanged authority | Content-selection experiment is independent of storage; no new strategy claimed |
| Plan proposals | Private `<content-store-name>-plans/plans/<id>.json` | Room retains hash/revision, immutable approved content and execution/approval facts; no mutable duplicate proposal body |
| Conversation/attachment evidence and answer provenance | Existing private session/content storage; private `agent-library-history/library/answers/` and `origins/` documents | These are private Agent history, not ordinary shared source material |
| Ordinary workspace output | Original file in the existing authorized native/SAF workspace; DB registers reference/hash | No forced ZIP, transfer, new copy authority or automatic upload |

Two distinct recovery capabilities must not be conflated. **Existing SAF workspace reauthorization is implemented**: the Files picker preserves OS flags, `AppFileServices` persists only a real system grant, and `FilesScreenActions.grantTree` refreshes the same opaque scope. Revocation/provider/root mismatch fails closed.

**Explicit old-library restore is implemented** in the Knowledge more menu. The user chooses the old `library` folder once. `LibraryRestoreTree` only reads that selected tree using the actual OS-granted result; it never persists or manufactures permission. `KnowledgeLibraryRestore` validates current-format Markdown identities, bounded content and original attachments before publication. It imports into the current package-owned shared namespace, preserves logical note/source IDs and frozen source links, rebinds original-file references, and rebuilds the current catalog/search. It does not change the selected source, link a second live backend, import a Room database/private history, or enable Agent access. The UI explicitly says the original stays unchanged and is not synchronized. This is a one-time import, not takeover of another MediaStore owner's rows.

Identical already-restored content is reused; conflicting IDs/bytes are never overwritten. Missing attachments, malformed/empty selections, revoked access, changed input and storage failure do not return success. Partial publication retains the verified files and reports incomplete; explicit retry verifies/reuses the same content rather than deleting or duplicating it. Unfinished extraction/deletion states become incomplete content, never automatic resumed effects. Cancellation is checked before publication steps. Existing per-file publication receipts remain the recovery mechanism; no parallel migration system was added. Imports are bounded to 1024 entries/64 MiB observed bytes, 16 MiB per original, and the existing 4 MiB text/32 MiB catalog constraints. Normal new-library saves still require no picker.

`KnowledgeLibraryRestoreTest` covers stable IDs, original bytes, index rebuilds, conflicts, missing attachments, revoked access, interrupted or cancelled publication, oversized text and large binary originals. The fixed import slot and exact bytes must match uniquely. Ambiguous or changed originals fail. Restored metadata references the newly owned resource.

To restore, open Knowledge → more → Restore existing library, select the old `library` folder and grant read access. The app imports into its current shared namespace once. Later source edits are independent.

## Shared metadata is not workflow authority

The follow-up security review found that `KnowledgeService.recovery` treated editable shared source states as instructions: DELETING could resume deletion, and QUEUED/EXTRACTING could resume extraction at startup. This path is removed. Startup now marks unfinished work INCOMPLETE without fetching or deleting; the user explicitly retries or deletes. Original content is retained. Storage failure remains visible, and explicit startup retry only refreshes/normalizes state. Private publication receipts retain their existing recovery role; no new workflow framework or compatibility reader was added.

Explicit extraction retry verifies the current document hash against the selected snapshot. Original reads/opening/extraction must resolve within that source's own original directory. A cross-source reference cannot borrow another source's files. Fresh capture eligibility comes from the current private import result, never an editable shared QUEUED flag. Duplicate reuse verifies the incoming text/URL and actual attachment bytes; changed shared fingerprints/targets cannot discard or retarget a new user import. These checks do not grant Agent permissions or automatically upload content.

## Documents directory and ownership

The [pinned AOSP MediaProvider source](https://android.googlesource.com/platform/packages/providers/MediaProvider/+/1de5478543444d53e5c6b5f682190f87fcfe2e64/src/com/android/providers/media/MediaProvider.java) permits Downloads and Documents for the generic Files insertion path, while its Downloads collection branch restricts that branch to Downloads. Therefore “Documents always requires SAF” was too broad. Old/reinstalled/other-package rows still need an appropriate access grant; sharing a directory does not share MediaStore ownership.

The owner subsequently approved `Documents/Helix/library/` as the production root. `MediaStoreDocuments` and its observation/fixture consumers now use the Files collection, with current-package ownership and namespace checks retained. Existing documents were not moved or deleted. There is no Downloads fallback, second live backend, package-name directory or new folder setting. A separately owned channel/reinstalled app still needs explicit old-library import/access; directory equality does not confer ownership.

To check the Files collection on a target API, publish synthetic Markdown and binary files, requery the owned rows, update and read the text, open the binary through a file descriptor, then remove the fixture rows. Verify that the permission state stays unchanged.

## Documents production path and manual terminal follow-up

Owner approved the production directory change after the feasibility probe. `MediaStoreDocuments` now uses Files on external-primary storage under `Documents/Helix/library/`, without a package-name path component. Catalog ownership, namespace checks, publication receipts, conflict handling and scoped original references remain enforced. Knowledge observation and synthetic consumers use the same collection. Other-package/reinstalled rows are not silently adopted; explicit restore remains a one-time user-authorized import. No real library was migrated or removed.

Manual terminal review found independent historical gates: UI counts hid new-session actions; fixed host binding slots and start-time retirement required old queries/settlement; Runtime counted retained no-proof journals as live capacity; and manual admission depended on background Job recovery. These historical gates are removed. Each start allocates a new durable identity, preserves old records, and uses the existing physical capacity/maintenance/authorization checks. A new intent journal is not refused solely because the history already contains 128 entries; bounded bulk maintenance inspection remains fail-closed. No old format reader, copied command or forced process kill was introduced.

The existing failed-start action now opens a fresh independent terminal and prepares a missing bundled environment through the existing installer. It reports ready only after the new PTY is RUNNING and its actual shell prompt was read, with bounded waiting and interruption propagation. Old connection-detach errors do not discard the new identity or block its connection; the old failure remains visible. This action does **not** promise to repair arbitrary Linux corruption, bypass system restrictions, reset the environment or prove old processes stopped. Damaged environment/OS/physical-resource failures still require their actual remedy; destructive rebuild is not automatic. The redundant refresh/reset-all recovery controls were removed, retaining selected-session close/reconnect, local display clearing and genuine runtime maintenance.

For terminal recovery, seed more synthetic UNKNOWN records than physical terminal slots. Open a distinct shell, verify its prompt and command output, and check that the prior records and bindings remain unchanged. Exercise reconnect, capacity, explicit close and lease termination separately.
