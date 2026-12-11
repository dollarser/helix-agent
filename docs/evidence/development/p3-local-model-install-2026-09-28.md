# P3 本地模型安装最小闭环（2026-09-28）

## 产品合同

- Models → On-device 默认进入精选目录；保留“高级导入”供精确 HTTPS URL + SHA-256 + byte size。
- 精选条目不是 display-name trust：资产 identity 仍是 exact bytes / SHA-256。目录固定 repository、40-char revision、filename、size、SHA、quantization、license、tested context 与证据级别。
- 当前条目：
  - `Qwen3-0.6B-Q4_K_M.gguf`，396,705,472 bytes，SHA `ac2d97712095a558e31573f62f466a3f9d93990898b0ec79d7c974c1780d524a`，Apache-2.0；ModelScope `6091bc857fe0dffa19c581a7ccc7def1b126ff54`，Hugging Face `f2d6f9ca53a254cc379437c49e4b2eb447f779df`；仅标 compatibility evidence。
  - `Qwen3-4B-Instruct-2507-Q4_K_M.gguf`，2,497,281,120 bytes，SHA `3605803b982cb64aead44f6c1b2ae36e3acdb41d8e46c8a94c6533bc4c67e597`，Apache-2.0；ModelScope `0b0406b39725d752255ffeb48f102c66f98e14aa`，Hugging Face `18727206c51467496bfba014368bd0a30e97f411`；只声明 HXA-222 fixed-task evidence，不外推手机推荐。
- 生产手动 URL 必须 HTTPS 且不重定向。精选 URL 可跟随最多 4 次重定向，但目标仍须 HTTPS 且 hostname 属于该来源允许的 host suffix；不会把 `modelscope.cn.evil.example` 等前缀伪装域视为可信。
- 安装前执行 `ModelAssetStore.requireCanPublish()` 与 `StorageManager.getAllocatableBytes()`。空间预算为剩余 transfer + 一份完整 verified publish + 16 MiB reserve，匹配 cache partial 与 model-store `.part` 同时存在的真实峰值。
- 已有 partial 请求只有精确 `206 Content-Range(offset,total)` 才 append；`200` 重新覆盖。错误 range/hash/GGUF/完整坏 partial fail closed 并删除不安全 partial。Cancellation/普通 IO 中断不被误当 corruption，保留 partial 供相同 hash/size 恢复。已校验重复安装直接复用资产，不再联网。
- 原子发布成功后写入 ON_DEVICE_ASSET / ON_DEVICE_LOCAL Provider，再立即执行既有 connection probe；连接通过才继续 capability probe。probe 失败不删除 verified asset。
- 安装从不自动切 Session。只有用户明确点击“用于当前会话”才调用现有 `ChatService.selectSessionModel`，只影响当前会话 future turns，运行中 turn gate 仍生效，其它 Session 不变。

## Host 验证

新增 `LocalModelDownloaderTest` 与 catalog/asset tests 覆盖：

- fresh `200` 下载 + atomic publish；
- 已有 partial 对 `200` restart，不 append；
- cancellation 保留 partial，后续精确 `206` resume；
- 错位 `Content-Range` 删除 unsafe partial；
- hash mismatch 不发布；完整但 digest-invalid partial 被清理且不发网络；
- disk preflight 在打开连接前拒绝；
- verified duplicate install 不发第二次网络请求；
- quota/count preflight 与 publish admission 一致；
- curated revisions / HTTPS source / redirect host-family contract。

测试脚本：`scripts/debug/2026-09-28/run-p3-local-model-install.py`。脚本不下载权重；只接受工作区已保留并再次校验 size/SHA 的 HXA-222 0.6B GGUF，在 host `127.0.0.1` 启动支持 Range 的受控 server，再由 owned emulator runner 使用 `adb reverse` 暴露到 Android loopback。生产仍不允许 cleartext；AndroidTest 只通过 internal test seam 进入同一 downloader/install/probe orchestration。
