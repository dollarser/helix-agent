# Hilex

[简体中文](README.md) | **English**

Hilex is an open-source Android AI assistant. Ask it to compare web pages, edit documents, or turn a conversation into a file on your phone. You choose the model, working directory and permissions.

[Try your first task](#first-task-save-and-check-a-to-do-list) · [Changelog](CHANGELOG.md) · [Documentation (Chinese)](docs/README.md)

## Download and choose a channel

**Stable release 0.1.0 · Android 10 or later · ARM64**

| Download | What you can do |
| --- | --- |
| [Standard APK](https://github.com/dollarser/helix-agent/releases/download/v0.1.0/helix-v0.1.0-consumer-arm64-v8a.apk) | Chat, browse the web, work with documents and manage a local library |
| [Pro APK](https://github.com/dollarser/helix-agent/releases/download/v0.1.0/helix-v0.1.0-developer-arm64-v8a.apk) | Use the Standard features, operate other apps and work in a Linux terminal |

Both editions support custom APIs and on-device models. On-device models and offline speech weights download separately. [Release notes](https://github.com/dollarser/helix-agent/releases/tag/v0.1.0) · [SHA-256 checksums](https://github.com/dollarser/helix-agent/releases/download/v0.1.0/SHA256SUMS) · [ModelScope mirror](https://modelscope.cn/datasets/dollars/Helix)

**Coming from a preview?** You can install the 0.1.0 APK directly from the table above. The stable app installs alongside the preview. Your existing conversations and settings stay in the preview, so keep it installed to access them. The revised 0.0.16 preview can also find the matching stable edition in the app.

## First task: save and check a to-do list

1. Verify the APK against the checksums above, then open it and confirm installation in Android’s package installer. You can skip the optional notification, battery and overlay prompts on first launch.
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
- **Check a source.** Share an Office document to the local library. Select that source in chat, ask a question and open the citation to check the Word passage or slide. Hilex only sends the selected or retrieved material to the model. [Workspace guide (Chinese)](docs/product/workspace.md)
- **Research a topic.** Ask Hilex to compare two web pages and save its findings in the project directory. Start another conversation in the same project to continue working with those files. [Projects (Chinese)](docs/product/projects.md)
- **Dictate a note.** Dictate into the composer, review the draft and send it when ready. Online voice asks for confirmation on first use. You can also listen to the reply.

### Mobile interaction

In Hilex Pro, use the composer's plus menu to select the Mobile Use plugin. Missing setup leads to the relevant settings and is checked again on return. You do not need every backend permission. The default scope is the whole phone; you can select specific applications. Individual calls still follow scope and approval checks.

During a task, open chat from the overlay to continue the conversation, answer questions or review approvals. Reusable steps are saved as Markdown per app. Open **Saved workflows** in Mobile Use settings to review or delete them.

Root, Shizuku and accessibility provide different capabilities and cannot operate every application. Hilex Pro's ADB helper starts from an authorized computer without Root or Shizuku. See the [usage guide](docs/development/computer-adb-helper.md) for supported systems, package requirements and setup.

## Permissions and data

- Remote model and voice services receive the messages, excerpts, images or tool results needed for the task. Tools with network access can also go online when you use an on-device model.
- New notes and sources are stored in `Documents/Hilex/library/`. The library also reads files owned by this app in `Documents/Helix/library/`. Conversations and account credentials are private. Follow Android’s storage permission prompt when working with shared files.
- Native JavaScript access is on by default. Native scripts can use the app’s file and network permissions. Turn off native access in **Settings → Permissions & safety** to run new scripts in an isolated process. Tool calls from scripts have a separate switch and use the conversation’s permissions.
- Stopping a task leaves any changes already made in place. Check the file or target app before retrying an uncertain action. Before upgrading, save important material and check [what a local backup covers (Chinese)](docs/adr/workspace/008-content-backup.md).

## Drafting a Douyin reply from Hilex chat

Hilex Pro opened Douyin on its background display, selected a video comment and typed the requested reply, `Thanks for sharing!`. The preview in Hilex chat shows the draft with the cursor at the end. The reply was left unsent.

[<img src="docs/assets/readme/douyin-comment-draft.png" width="420" alt="Hilex chat with a background preview of Douyin showing the video comment reply before sending">](docs/assets/readme/douyin-comment-draft.png)

## Help and contribution

- [Documentation](docs/README.md) · [Status](docs/development/status.md) · [Architecture](docs/architecture/overview.md) · [Decisions](docs/adr/README.md)
- [Report an issue](https://github.com/dollarser/helix-agent/issues) with version, channel, device/Android, model and reproduction steps. Remove credentials and private data.
- [Contribution guide](CONTRIBUTING.md) · Maintainer: [dollarser](https://github.com/dollarser)
- [Build from source](docs/development/environment.md) · [Verification and CI](docs/development/verification-matrix.md#history-ci)

## License

Hilex-owned source is [Apache License 2.0](LICENSE). Third-party libraries, runtimes, tools and weights retain their own licenses. [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) records attribution and distribution requirements, not a complete release SBOM. Each release body lists exact artifacts, checksums and corresponding-source links.

Hilex Pro FFmpeg: [corresponding sources, build recipes and licenses](https://github.com/dollarser/helix-agent/releases/download/runtime-assets-20260917/helix-ffmpeg-9.0.2-ready-av1-20261113-notice-source.tar.gz). See [third-party notices](THIRD_PARTY_NOTICES.md).
