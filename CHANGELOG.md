# Changelog

[简体中文](CHANGELOG.zh-CN.md) | **English**

Notable changes for users, newest first. Entries are curated rather than copied from commit logs, using the grouping approach of [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Development previews do not promise stable data or API compatibility. Published dates below use UTC; an unreleased candidate has no release date.

## [0.1.0](https://github.com/dollarser/helix-agent/releases/tag/v0.1.0) - 2026-12-08 (Stable release)

[Release notes](https://github.com/dollarser/helix-agent/releases/tag/v0.1.0)

[Standard ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.1.0/helix-v0.1.0-consumer-arm64-v8a.apk) · [Pro ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.1.0/helix-v0.1.0-developer-arm64-v8a.apk)

### New features

- Tap the context indicator in chat to see input usage. Automatic compaction follows the input percentage, and each request still reserves room for its reply.
- Expand projects in All conversations and use the gear to edit or delete a project. Its conversations are preserved. You can clear the default project on a new draft.
- In Pro, open a new terminal in the selected directory from Files and manage the required system permissions directly in Mobile Use settings.
- In Hilex Pro, use `su` or `rish` from the Linux terminal to open an Android shell with device authorization. The regular terminal prompt now shows the current directory.

### Improvements

- Standard and Pro install alongside their previews with separate app data. The revised 0.0.16 preview discovers its matching stable edition. Users of the original 0.0.16 can install it directly from the release page. Existing conversations and settings stay in the preview.
- Exporting a backup creates a new ZIP even when the name already exists. Browse the trash by page, confirm which entries to empty and retry just the failed entries.
- Standalone SVG previews use DOMPurify 3.5.1 for sanitization. The HTTP client has been updated to OkHttp 5.5.1.

### Fixes

- The knowledge library isolates documents with duplicate IDs. Sending a message in an idle conversation starts a new turn without briefly showing the message as queued.
- When exporting a file from its preview to a new document, the Android save dialog receives the file’s MIME type and suggests its original name, including any extension.

## [0.0.16](https://github.com/dollarser/helix-agent/releases/tag/v0.0.16) - 2026-12-03 (Development preview)

[Release notes](docs/product/releases/v0.0.16.en.md)

[Standard ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.16/helix-v0.0.16-consumer-arm64-v8a.apk) · [Advanced ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.16/helix-v0.0.16-developer-arm64-v8a.apk)

### Improvements

- Install this preview over 0.0.15 in the same channel. It detects future compatible stable releases, which install as separate apps.

## [0.0.15](https://github.com/dollarser/helix-agent/releases/tag/v0.0.15) - 2026-12-02 (Development preview)

[Release notes](docs/product/releases/v0.0.15.en.md)

[Standard ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.15/helix-v0.0.15-consumer-arm64-v8a.apk) · [Advanced ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.15/helix-v0.0.15-developer-arm64-v8a.apk)

### New features

- In Advanced, Mobile Use can search for controls by app package name. When two apps show a button with the same label, the search can target the intended app.

### Improvements

- In Advanced, sign in to a Codex, Claude, GitHub Copilot, Google Antigravity or Grok subscription to refresh the models available to your account. The connection check reads the catalog. Select a model to test whether it can reply.
- Model settings prompt you to sign in again when a saved subscription model needs authentication. For sources that cannot list models, enter a model ID to test it.
- After Mobile Use verifies an action, the target app stays on the main or background display by default. You can ask Helix to switch back.

### Bug fixes

- Fixed preset models appearing before subscription sign-in. An empty account catalog leaves the list empty, and a failed request shows an error.
- Grok (X Premium) now uses its subscription proxy to fetch models and send conversations. Users with an xAI API key can still configure it separately.

### Documentation

- The [release notes](docs/product/releases/v0.0.15.en.md) explain how to check a subscription connection, test a model and keep the target app on its current display.

## [0.0.14](https://github.com/dollarser/helix-agent/releases/tag/v0.0.14) - 2026-12-01 (Development preview)

[Release notes](docs/product/releases/v0.0.14.en.md)

[Standard ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.14/helix-v0.0.14-consumer-arm64-v8a.apk) · [Advanced ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.14/helix-v0.0.14-developer-arm64-v8a.apk)

### New features

- If an incompatible database prevents startup, you can rebuild just the database without restarting the phone. This clears conversations, tasks, settings and authorization records in the database and cancels their reminders. Credentials, models and Linux files stored outside the database are preserved.

### Improvements

- Sending the same message again or manually rerunning a scheduled task creates a new request with its own authorization check. Earlier results stay available for review, and duplicate delivery of the same request runs it only once.
- Selecting Stop during a turn asks Helix to interrupt its foreground JavaScript script. Helix records whether the interruption was confirmed and flags actions whose effects are still uncertain for review.

### Bug fixes

- Fixed an issue that prevented starting a new chat while the previous draft was being saved. A late attachment confirmation from the old chat can no longer send or clear the new draft.
- After an in-place update, Helix can open with a damaged terminal record if the main database is usable. In Advanced, you can still open a new terminal window when capacity is available.
- An idle native JavaScript service can run a new script even if the execution record is damaged, without a phone restart. If the service is busy, the running script can finish.

### Documentation

- The release notes list what a database rebuild clears and preserves, and explain how to check for updates manually and download the APK for your channel.

## [0.0.13](https://github.com/dollarser/helix-agent/releases/tag/v0.0.13) - 2026-11-30 (Development preview)

[Release notes](docs/product/releases/v0.0.13.en.md) · [v0.0.12 → v0.0.13](https://github.com/dollarser/helix-agent/compare/v0.0.12...v0.0.13)

[Standard ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.13/helix-v0.0.13-consumer-arm64-v8a.apk) · [Advanced ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.13/helix-v0.0.13-developer-arm64-v8a.apk)

Save important data before installing. An in-place update may fail or lose data. Uninstalling deletes private app data.

### New features

- Read PPT/PPTX slides and speaker notes in chat, edit DOCX/PPTX text in place or save a copy, and export static HTML reports to PDF.
- Search selected Office sources in the library and follow a citation back to a Word block or presentation slide.
- In Advanced, continue a conversation, answer pending questions and review approvals from the mobile overlay. Save and reuse Markdown workflows per app.

### Improvements

- JavaScript scripts can wait for independent tool calls with `await` and `Promise.all`. Each call follows the conversation’s permissions. When the engine provides a location, script errors show the line in your script, including after `await`.
- JavaScript native access is on by default unless you previously turned it off. Native scripts can access files and the network with the app’s permissions. Turn it off in runtime settings to use isolated execution by default.
- Large text files can be transformed in batches and the results appended to an existing file, preserving line breaks across batches.
- Search folders recursively, reopen browser tabs and retry downloads. Mobile Use adjusts preview resolution to the window width and reuses unchanged frames.

### Bug fixes

- PPTX tables preserve empty columns, and edits flag duplicate text across text boxes and cells on a slide. PDF export respects CSS alpha, and the library opens Office originals with their detected type.
- Advanced background Linux jobs report known runner failures separately from the command’s exit status. An unavailable exit code stays unknown.
- Switching conversations while the overlay opens preserves the new selection. Selecting the background display now checks backend availability immediately.

### Documentation

- The document plugin guide explains in-place edits, saving copies, matching table text and specifying translucent PDF colors.

## [0.0.12](https://github.com/dollarser/helix-agent/releases/tag/v0.0.12) - 2026-11-18 (Development preview)

### New features

- Sign in with an email and password, register without choosing a username, and rename a signed-in account without re-entering its password.

### Improvements

- Manage the avatar and username in one profile. Registration returns to sign-in with the email filled in. Registration, password recovery and email binding use a single verification card.
- The model catalog is cached for five minutes and remains available if refresh fails. A removed model stays selected until you switch. Non-image attachments are read on demand through stable references.

### Bug fixes

- Fixed PDF/DOCX attachment references. Long chat titles no longer obscure timestamps, lists hide internal paths, and returning from account screens causes less flicker.

[Release notes](docs/product/releases/v0.0.12.en.md) · [v0.0.11 → v0.0.12](https://github.com/dollarser/helix-agent/compare/v0.0.11...v0.0.12)

## [0.0.11](https://github.com/dollarser/helix-agent/releases/tag/v0.0.11) - 2026-11-14 (GitHub development preview)

[Changes since v0.0.10](https://github.com/dollarser/helix-agent/compare/v0.0.10...v0.0.11) · [Release notes](docs/product/releases/v0.0.11.en.md) · [中文说明](docs/product/releases/v0.0.11.md)

### New features

- Manual update checks in Settings → About Helix, using ModelScope metadata to select the newest semantic version for the installed package and device ABI. A separate action opens the browser download; there are no background checks, automatic installations or data clearing.
- Separate permissions for cross-session history, management, creation and task delivery, including queued work and redirecting an active turn.
- Bounded public web fetching, browser search/form actions and opt-in search providers.
- Binary MCP Resources delivered as managed file artifacts, plus plugin-owned skills, composer skill tokens and slash discovery.
- Advanced FFmpeg media workflows through the existing PRoot/Job runtime.
- Computer ADB helper support for non-debuggable Advanced builds on Android 12+, using app-issued, one-use, process-bound handoff tickets. Standard has no helper entry; wireless pairing and cross-process task recovery are not added.

### Improvements

- API settings use one page with unified save/cancel, separate connection/model checks and model pickers grouped by service.
- Tool calls show compact summaries with grouped, copyable details. Business content and internal diagnostics are presented separately without rewriting stored tool, model or audit records.
- Context compaction, bounded tool discovery, cache accounting and Goal coordination preserve durable execution and recovery boundaries.
- Local release acceptance now requires actual conversations, successful tool-result backfill, history after process restart, cancellation, no replay and continuation. Optional UI refinements are checked separately.

### Bug fixes

- Ordinary conversations failing before the model request because the production Room store rejected the bounded `tools.cost` diagnostic. Unknown diagnostic types and payload limits remain enforced.
- Real SAF search, revocation, directory handoff and refresh/layout handling.
- MediaCodec initialization using an encoder flush, whose behavior is only defined for decoders. Support still depends on the device codec, dimensions and pixel format.

### Documentation

- FFmpeg's packaged notice describes its integrated runtime and bounded Android checks. Native bytes and original licenses are preserved; exact corresponding-source materials are linked from the release notes.
- Chinese and English READMEs focus on core capabilities, real interface previews and GitHub/ModelScope downloads. Version changes move to bilingual changelogs with verified historical dates and explicit preview upgrade risks.

### Upgrade and validation notes

VersionName is 0.0.11; versionCode and Helix-owned internal versions remain 1. The database structure differs from v0.0.10. In-place installation and historical data retention are not guaranteed; incompatible database reconstruction requires independent confirmation. Android may reject installation over a preview with a higher versionCode. Do not uninstall merely to bypass this: uninstalling removes private application data. Published v0.0.10 tags and artifacts remain unchanged.

Both channels of the combined candidate passed the real-Room Debug core, focused update/About checks, isolated non-debuggable R8 conversation checks and complete host gate. See the [release notes](docs/product/releases/v0.0.11.en.md#final-core-acceptance-and-historical-evidence) for exact methods, devices and limits. Earlier phone entry/media checks are identified separately. GitHub and ModelScope provide the same two development-signed ARM64 APKs, and the ModelScope update manifest is live. v0.0.10 has no in-app update entry, so the first upgrade requires a manual download. Both channels passed a system-installer cover upgrade and the 0.0.11 live update check on an isolated API36 emulator; this is not a general historical-data compatibility guarantee. The source tag is fixed at `a957defd`; later publication-documentation commits are not APK build sources. See the [release body](https://github.com/dollarser/helix-agent/releases/tag/v0.0.11) for exact identities and CI.

## [0.0.10](https://github.com/dollarser/helix-agent/releases/tag/v0.0.10) - 2026-11-06 (Development preview)

### New features

- Project-aware conversation drafts, scoped working directories, source retrieval and richer file/result previews.
- Root task-screen support, adjustable previews, portable local application backups and optional first-launch permission setup.
- Inline math, offline Mermaid/SVG previews, continuous dictation and reply playback improvements.

### Improvements

- Unified plugin/skill/expert management, leaner conversation menus and explicit configuration-on-selection flows.
- More actionable Mobile Use token/frame recovery, retained background tasks and bounded diagnostic history.
- Fast staged checks and exact-push-snapshot local hooks complement the retained CI gates.

### Bug fixes

- Browser input/ownership restoration, model selection after account changes, SAF grants and complete bounded text reading.
- Interrupted backup cleanup and startup database-reinspection failures.

### Upgrade notes

VersionCode stays 1 and the development signing certificate is unchanged. Room schema compatibility does not cover old expert payloads: save expert instructions and important content before upgrading. Existing plain-text entries require an external one-time conversion of an offline database copy; v0.0.9 has no deletion UI. Alternatively, defer upgrading or explicitly accept loss of private app data through a clean install. There is no automatic migration or clearing. Computer ADB helper remains Developer Debug-only, not a feature of the published Release APKs.

[中文版本说明](docs/product/releases/v0.0.10.md) · [English release notes](docs/product/releases/v0.0.10.en.md) · [Full source comparison](https://github.com/dollarser/helix-agent/compare/v0.0.9...v0.0.10)

## 0.0.9 - 2026-10-29

### New features

- Create, edit and import experts in Settings. A conversation keeps a snapshot of the instructions it selected.

### Improvements

- The chat add menu focuses on materials, references and available capabilities. Search or retry in the reference picker, and apply plugin selections together.

### Bug fixes

- Cancelling dictation preserves the draft. Failed or empty recognition can be retried in the same panel.

[Release notes](docs/product/releases/v0.0.9.en.md) · [v0.0.8 → v0.0.9](https://github.com/dollarser/helix-agent/compare/v0.0.8...v0.0.9)

[Release](https://github.com/dollarser/helix-agent/releases/tag/v0.0.9)

## 0.0.8

### New features

- Knowledge entries, notes, imported sources and attachments use open files in shared storage. Restore a library with Android authorization and cite selected content in chat.

### Improvements

- Offline speech recognition models are downloaded on demand, with clearer download, cancellation and failure feedback.

### Bug fixes

- In Advanced, stopped or unresolved older tasks no longer block a new terminal. The terminal reports readiness after receiving a shell prompt.

[Release notes](docs/product/releases/v0.0.8.en.md) · [v0.0.7 → v0.0.8](https://github.com/dollarser/helix-agent/compare/v0.0.7...v0.0.8)

## 0.0.7 - 2026-10-24

### New features

- Sign in to access built-in models. The library separates original sources, Markdown notes and questions about sources.

### Improvements

- Edit a sent message as a draft before sending it again. Advanced Linux jobs run in the authorized workspace by default and leave generated files there.
- Cloud speech supports segmented requests and continuous streaming. Stop playback independently of the agent.

[Release notes](docs/product/releases/v0.0.7.en.md) · [v0.0.6 → v0.0.7](https://github.com/dollarser/helix-agent/compare/v0.0.6...v0.0.7)

[Publication record](docs/evidence/development/v0.0.7-publication-2026-10-24.md)

## 0.0.6

### New features

- Select built-in models from a live catalog without supplying an API key.

### Improvements

- Save or cancel model and reasoning settings together. Advanced prepares its Linux environment on the first authorized job or manual terminal launch.

### Bug fixes

- Fixed missing standard output from Linux jobs, directory cleanup following symlinks outside the target, and automatic titles overwriting manual names.

[Release notes](docs/product/releases/v0.0.6.en.md) · [v0.0.5 → v0.0.6](https://github.com/dollarser/helix-agent/compare/v0.0.5...v0.0.6)

The October 18 redistribution kept the same version. The local candidate documented on October 20 did not replace those downloads.
