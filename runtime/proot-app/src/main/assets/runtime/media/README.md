# FFmpeg reference for the Hilex Pro terminal

## Option lookup and video frame synchronization

Inside PRoot, check the installed version with `ffmpeg -version` and look up CLI options with `ffmpeg -h full`. Encoders and filters have their own options: use `ffmpeg -h encoder=NAME` or `ffmpeg -h filter=NAME`. `ffmpeg -encoders` and `ffmpeg -decoders` list encoding and decoding support separately.

`-vsync` is obsolete. In the bundled FFmpeg 9.0.2, set video frame synchronization with the output option `-fps_mode`. To preserve input frame timestamps, specify `-fps_mode passthrough` before the corresponding output filename (replaces `-vsync 0`). Extracting a single frame usually needs no sync option.

## Build and device limits

- PRoot exposes the bundled Android/Bionic executables through a system-linker bridge that forwards their arguments. Check `HILEX_FFMPEG_BRIDGE` for the bridge environment. Report missing commands or an unavailable runtime. PRoot shares the app’s UID and permissions.
- **Camera, microphone and screen recording**: This build has no capture device inputs. Record with the Android camera, an audio recorder or the device’s system screen recorder, then pass the saved file to FFmpeg. System and source-app restrictions determine which app content and internal audio a screen recording can capture.
- **File picker and remote media**: Android file pickers return `content://` URIs that require access through the app’s file permissions. Copy an authorized input into the workspace and use its guest path. The bundled FFmpeg provides only the `file`, `pipe` and `fd` protocols. Download remote media files locally with an authorized download tool. Live streams and streaming playlists require a tool that supports their protocol and format.
- **Video decoding and encoding**: Software decoding is available for H.264, HEVC, VP8, VP9 and AV1. FFmpeg can also decode and encode H.264 and HEVC through Android MediaCodec using `h264_mediacodec` and `hevc_mediacodec`, respectively. Place `-c:v` and the codec name before the corresponding `-i` to select the input decoder, or before the corresponding output filename to select the output encoder. The device may provide a hardware or software MediaCodec implementation. Supported resolutions, codec profiles and pixel formats vary by device.

  The build omits x264, x265 and all VP8, VP9 and AV1 encoders. To change containers, `-c:v copy` preserves the video encoding when the destination container supports the source stream. Scaling, cropping or burning in subtitles requires re-encoding. If the requested output allows a different codec, the `mpeg4` software encoder produces MPEG-4 Part 2. Check the output codec with `ffprobe` and decode a short segment.
- **Playback and preview**: The package provides `ffmpeg` and `ffprobe` and omits `ffplay`. Open the exported file in an Android player to check continuous playback and audio/video sync. For still-frame inspection, use `view_image`.
- No fonts are bundled. Available fonts under `/system/fonts` vary by device. For libass, `fontsdir` loads fonts, but the default Arial family may be absent. Select a loaded family in the ASS style or `force_style`. For `drawtext`, `fontfile` must be readable. Check rendered frames for missing glyphs or text even when the command succeeds. Subtitles, concat lists and external fonts use normal input permissions. Do not export system fonts.

## Workspace and job results

- The `bash` tool runs `script` through `/bin/bash -c`. Quote paths containing spaces and filter expressions for the shell. Writes under the mounted `/workspace` can affect original files. Choose a separate output path and use `-n` to prevent overwrites when preserving originals. Check for partial outputs after failure or cancellation.
- The guest’s `/tmp` is for intermediate files. To inspect an image with `view_image`, write it under `/workspace` before the producing job exits and pass its workspace-relative path. List final files for registration in `artifacts` using workspace-relative paths.
- Synchronous jobs default to 60 seconds. For longer jobs, `run_in_background: true` defaults to 300 seconds, with a maximum of 1800. Acceptance only acknowledges the job. Use `originalCallId` and `jobs_await` to collect its result. Cancellation or failed collection does not authorize replay or quota renewal. A nonzero exit leaves any written files unregistered as successful artifacts.

## Results that can look correct

- Stream-copy cuts depend on keyframe positions. Android `MediaMetadataRetriever` with `OPTION_CLOSEST_SYNC` can return the same keyframe at several timestamps. To inspect changes between keyframes, use `OPTION_CLOSEST` or FFmpeg decoding and compare the actual images.
- Use `ffprobe` to check the codec, dimensions, duration, timestamps and retained tracks relevant to the request. Verify target-size bitrate estimates against the final byte count. Exit status and artifact registration alone cannot establish visual or audio correctness.
- Converting HDR to SDR requires tone mapping. Changing only the color tags leaves the pixel values unchanged. Check the output transfer characteristics, primaries and metadata, and inspect the rendered brightness and colors.
- Masking pixels can leave sensitive information in audio, subtitles or metadata. Check which tracks and metadata the task calls for retaining. Prefer solid coverage for sensitive areas and verify it throughout the requested interval.
