# FFmpeg through the existing Hilex Linux Job

Advanced only. Run `ffmpeg` and `ffprobe` with `bash` for synchronous commands or set `run_in_background: true` on the same tool for background jobs. This is the packaged Ready-AV1 Android/Bionic binary exposed inside PRoot through an explicit system-linker bridge, not a musl package, new Service, or separate execution engine. No new permission is granted. PRoot shares Hilex UID and permissions and is not a security sandbox.

## Discover before processing

Use `ffmpeg -version`, `ffmpeg -encoders`, `ffmpeg -decoders`, `ffmpeg -filters`, `ffmpeg -formats`, `ffmpeg -protocols` and targeted `ffmpeg -h filter=NAME`. Compiled components are not a claim that every codec/device combination works. The bridge indicator is `HILEX_FFMPEG_BRIDGE`; absent commands or unavailable Runtime must be reported, not installed or replaced automatically.

## Input, output and time

Linux jobs mount the approved local workspace at /workspace. Read files in their existing directories. To keep the original, choose a separate output path and use FFmpeg `-n` to refuse overwriting existing files. List final workspace-relative file paths in `artifacts` to register them.

Verify that the input is accessible in the mounted workspace before invoking FFmpeg. URI-only locations require a supported file access path. Use `file --mime-type -b -- "$input"` to identify a file by content. To list stream codecs, run `ffprobe -v error -show_streams -of json "$input" | jq -r '.streams[].codec_name'`.

Keep intermediate files in the job’s `/tmp`. For a frame you want to inspect, write it to `/workspace` before the producing job exits. For example, `ffmpeg -n -i input.mp4 -frames:v 1 /workspace/frame.png` writes one frame. After the command succeeds, call `view_image` with `{"path":"frame.png"}` from the same workspace directory. The native image tool cannot open the guest’s `/tmp`. Partial writes to the workspace can remain after failure or cancellation.

When sampling a video with Android `MediaMetadataRetriever`, `OPTION_CLOSEST_SYNC` returns the nearest sync frame. Several timestamps can select the same frame. To inspect changes between keyframes, use `OPTION_CLOSEST` or decode frames with FFmpeg. Compare the actual images before reporting a change in the scene.

The short tool defaults to 60 seconds. For longer work use the existing background Job (default 300 seconds, maximum 1800), observe by originalCallId / jobs_await, and collect the original result. Acceptance is not completion. Cancel and failed collection do not authorize replay or automatic quota renewal. A nonzero process exit does not publish produced output files as successful artifacts.

## Native CLI, not five presets

All argument combinations supported by this build may be used: multiple inputs, stream mapping, filter_complex, concat, segment, subtitles, drawtext, loudnorm, masks, GIF/WebP, audio conversion and stream copy. Pass the entire invocation in `script`. The job runs it with `/bin/bash -c`, so use shell quoting for filenames and filter expressions. The FFmpeg bridge forwards the resulting arguments unchanged.

H.264/HEVC software decoders and dav1d AV1 decoding are packaged. AV1, x264 and x265 software encoders are NOT packaged. H.264/HEVC MediaCodec encoding is a device-dependent path; the prior candidate used `-ndk_codec 1 -ndk_async 1 -flags -global_header -bsf:v extract_extradata`. Verify the exact device's output; never declare success from exit code zero or silently change codecs. Network protocols and capture devices are not compiled in. Use authorized download tools separately.

## Validation and privacy

Probe input and output streams with ffprobe. Check expected codec, dimensions, duration/frame counts, audio/subtitle tracks, timestamps and actual file size; perform a bounded decode check where useful. Result-file integrity/registration does not prove semantic editing correctness. Frame-accurate cuts differ from keyframe-dependent stream-copy cuts. Target-size bitrate calculations are estimates until output bytes are measured.

Do not relabel HDR as SDR. This build has no accepted HDR tone-mapping workflow. Detect transfer/primaries/metadata and disclose unknown color handling. User/model chooses whether to preserve metadata, audio and subtitles; a blurred rectangle does not remove those other data channels. Solid redaction is preferable for sensitive content and needs coverage verification.

No fonts are bundled. Discover readable system fonts under /system/fonts or use an explicitly authorized font input. Do not assume a particular OEM font path. Extra subtitle/concat/font files are inputs and use normal file/execution permission. Do not copy or export system font files as artifacts. This build has no automatic system font provider for libass: `fontsdir` loads fonts but does not guarantee that the default Arial family exists. Select an actual loaded family with `force_style=Fontname=...` (for example Roboto on the tested API36 emulator), or specify the family in the ASS style. For drawtext, use an existing `fontfile`. Verify rendered frames; a successful subtitle command can still produce unchanged pixels when its family is unavailable.

Current host/package validation is distinct from executing this bridge on Android. Consult the HXA-240 evidence for the exact tested scope; an old standalone emulator result does not certify a new bridge build.
