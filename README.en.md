# Helix

[简体中文](README.md) | **English**

**An open-source Android AI agent that turns model responses into actions on your phone.**

Helix brings mobile interaction, a browser, files and tools into one conversation. Choose a model, project and access scope; inspect execution and continue working with the resulting files. Helix is an independent Apache-2.0 project and does not require OEM integration.

[Latest downloads: GitHub Releases](https://github.com/dollarser/helix-agent/releases) · [ModelScope](https://modelscope.cn/datasets/dollars/Helix) · [Changelog](CHANGELOG.md) · [Documentation](docs/README.md) · [Issues](https://github.com/dollarser/helix-agent/issues) · [Contributing](CONTRIBUTING.md)

## Download and choose a channel

> **Development preview: Android 10+, ARM64 APKs.** These are not stable releases and use a development certificate. In-place updates and historical data retention are not guaranteed. Save important material first; uninstalling removes private application data. Check the downloaded version's notes for features, signing and upgrade conditions, and the [changelog](CHANGELOG.md) for version changes.

Choose **Standard** for chat, browsing, documents and your local library. Choose **Advanced** if you also want Helix to operate other apps or use a Linux terminal. Both support custom APIs and on-device models. Model and offline speech downloads are separate from the APK.

**v0.0.13 development preview · 2026-11-30 UTC.** Both channels can edit Word and PowerPoint text, export static HTML to PDF and check Office source passages from knowledge citations. Advanced also supports chat from the Mobile Use overlay. [Release notes](docs/product/releases/v0.0.13.en.md)

[Standard ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.13/helix-v0.0.13-consumer-arm64-v8a.apk) · [Advanced ARM64](https://modelscope.cn/datasets/dollars/Helix/resolve/master/releases/v0.0.13/helix-v0.0.13-developer-arm64-v8a.apk)

**v0.0.14 candidate (unreleased).** You can start a new conversation or explicitly retry a task while an earlier result awaits review. [Candidate notes](docs/product/releases/v0.0.14.en.md)

## First task: save and check a to-do list

1. Install the APK after checking its SHA-256 against the release notes. You can skip the optional notification, battery and overlay prompts on first launch.
2. Sign in to use a built-in model, configure your own API, or download an on-device model. Remote services may charge for usage.
3. Start a conversation, choose a writable working directory, and send this request.

```text
Group these tasks into morning, afternoon and evening, then save tomorrow.md:
10am meeting, mail a parcel in the afternoon, buy milk in the evening.
Do not invent additional times. Read the file back and verify the content.
```

4. Open `tomorrow.md` in the file manager. Check that all three tasks are present and only the meeting has a specific time. You can then share the file.

## More tasks to try

- **Edit a document.** Attach a DOCX or PPTX, then use the **+** menu in the composer to select the **Documents** plugin. Try “Change the payment term from ‘30 days’ to ‘45 days’ and save a separate copy.” Open the new file to check the change. A chat attachment is imported as a copy. [Document guide (Chinese)](docs/product/workspace.md#处理文档)
- **Check a source.** Share an Office document to the local library. Select that source in chat, ask a question and open the citation to check the Word passage or slide. Helix only sends the selected or retrieved material to the model. [Workspace guide (Chinese)](docs/product/workspace.md)
- **Research a topic.** Ask Helix to compare two web pages and save its findings in the project directory. Start another conversation in the same project to continue working with those files. [Projects (Chinese)](docs/product/projects.md)
- **Dictate a note.** Dictate into the composer, review the draft and send it when ready. Online voice asks for confirmation on first use. You can also listen to the reply.

### Mobile interaction

In Advanced, use the composer's plus menu to select the Mobile Use plugin. Missing setup leads to the relevant settings and is checked again on return. You do not need every backend permission. The default scope is the whole phone; you can select specific applications. Individual calls still follow scope and approval checks.

During a task, open chat from the overlay to continue the conversation, answer questions or review approvals. Reusable steps are saved as Markdown per app. Open **Saved workflows** in Mobile Use settings to review or delete them.

Root, Shizuku and accessibility provide different capabilities and cannot operate every application. Advanced's ADB helper starts from an authorized computer without Root or Shizuku. See the [usage guide](docs/development/computer-adb-helper.md) for supported systems, package requirements and setup.

## Permissions and data

- Remote model and voice services receive the messages, excerpts, images or tool results needed for the task. Tools with network access can also go online when you use an on-device model.
- Notes and sources are stored in shared `Documents/Helix/library/`. Conversations and account credentials are private. Choose which directories to grant access to.
- Native JavaScript access is enabled by default in v0.0.13 unless you previously disabled it. A native script can use the app’s file and network permissions. Turn it off in **Settings → Execution environments** to isolate new scripts by default. Tool calls from scripts have a separate switch and use the conversation’s permissions.
- Stopping a task leaves any changes already made in place. Check the file or target app before retrying an uncertain action. Before upgrading, save important material and check [what a local backup covers (Chinese)](docs/adr/workspace/008-content-backup.md).

## Interface preview

Real English-language screens from a development preview. The file preview uses a public example prepared for this demonstration, not model-generated output. No personal material or online account was used. Select an image to view it at full size.

| Conversation and approvals | Local file preview | Built-in plugins |
| --- | --- | --- |
| [<img src="docs/assets/readme/new-conversation-en.png" width="250" alt="New conversation with model selection, approval controls and attachments">](docs/assets/readme/new-conversation-en.png) | [<img src="docs/assets/readme/file-preview-en.png" width="250" alt="An opened public example text file with file details and attachment actions">](docs/assets/readme/file-preview-en.png) | [<img src="docs/assets/readme/built-in-plugins-en.png" width="250" alt="Built-in Browser, Chat Reply and Documents plugins">](docs/assets/readme/built-in-plugins-en.png) |

## Help and contribution

- [Documentation](docs/README.md) · [Status](docs/development/status.md) · [Architecture](docs/architecture/overview.md) · [Decisions](docs/adr/README.md)
- [Report an issue](https://github.com/dollarser/helix-agent/issues) with version, channel, device/Android, model and reproduction steps. Remove credentials and private data.
- [Contribution guide](CONTRIBUTING.md) · Maintainer: [dollarser](https://github.com/dollarser)
- [Build from source](docs/development/environment.md) · [Verification and CI](docs/development/verification-matrix.md#history-ci)

## License

Helix-owned source is [Apache License 2.0](LICENSE). Third-party libraries, runtimes, tools and weights retain their own licenses. [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) records attribution and distribution requirements, not a complete release SBOM. Each release body lists exact artifacts, checksums and corresponding-source links.

Advanced FFmpeg: [corresponding sources, build recipes and licenses](https://github.com/dollarser/helix-agent/releases/download/runtime-assets-20260917/helix-ffmpeg-9.0.2-ready-av1-20261113-notice-source.tar.gz). See [third-party notices](THIRD_PARTY_NOTICES.md).
