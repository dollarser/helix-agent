# HXA-222 本地模型：实现与 host 验证

## 实现

- provisioning / transport / auth 类型化组合矩阵，residence 从 transport 派生；Room 开发期 v1 baseline 更新，不新增 migration。
- `LocalModelProvider` 接入现有 ProviderFactory/ModelRequest/ModelEvent/probe；无 loopback server、网络 endpoint 或凭据。模型请求的 network egress 判定区分本地推理；后续工具仍走现有权限管线。
- `:model_runtime` 非导出私有进程，typed Binder + 只读模型 PFD + 有界请求/结果 PFD，主进程不加载 llama.cpp。
- cancel 必须证明 executor exit / Binder death；ACK、IPC 失败或强制终止均不能产生成功终态。重复/缺失 terminal 与截断工具调用 fail closed。
- 显式 HTTPS 下载、Range 重试、SHA-256/大小/GGUF 校验、原子发布、配额、卸载/删除；重建开发期数据库后重新登记保留文件。
- Provider 三组 UI；本地资产大小/CPU/context/threads、设备内 residence、probe、卸载与删除。不显示空 endpoint 或 API key。

## Native provenance

- upstream：<https://github.com/ggml-org/llama.cpp/tree/7fe450e19305b828c199d602c23a8337aaa1f03b>（v0.5.0）。
- archive SHA-256：`a6861d549427f814dc591c439e08206f67ffaba0248344d421589abf18199e67`，由 CMake FetchContent 固定和验证。
- NDK `28.2.13676358`、CMake `3.31.6`；CPU arm64-v8a / x86_64，JNI 16 KiB segment alignment。MIT 与所用 bundled dependency notices 随 APK assets 分发。
- 只使用模型内置模板和 upstream parser；本地诊断关闭，不记录 prompt/template exception 原文。

## Host 验证

针对最终边界运行：

```sh
./gradlew detekt \
  :app:compileConsumerDebugAndroidTestKotlin :app:compileDeveloperDebugAndroidTestKotlin \
  :provider:api:test :app:testConsumerDebugUnitTest :app:testDeveloperDebugUnitTest
./scripts/check-all.sh --all
./gradlew :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest
git diff --check
```

## 设备场景

- `LocalModelRuntimeDeviceTest`：服务非导出/独立进程、坏 digest、无效 GGUF load、可观察 Binder death。
- `LocalProviderLoopDeviceTest`：真实 ChatService/AgentLoop/Dispatcher/Room 配合本地 fake runtime，`time.now` → durable tool result → 第二次模型请求回填；禁止 network/credential 使用。编译不是轨迹通过。

首版默认 2048 context、2 threads、greedy，仅交付完整生成后的有界输出。工具目录大小影响所需 context。后续默认值和真实权重任务见[收口验证](hxa222-closeout-2026-09-28.md)。
