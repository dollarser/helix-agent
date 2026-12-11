# P4 首次成功联合旅程（2026-09-28）

## 固定旅程

`FirstSuccessJourneyDeviceTest` 采用两阶段 instrumentation：

1. setup phase 从 `pm clear` 后的干净 app data 开始；
2. 通过 P3 相同的 local model install/probe orchestration 从 host 受控 HTTP fixture 安装 pinned GGUF；
3. 使用 `ChatService.createSession()` 建立唯一当前 Session，自动获得 managed Workspace；
4. Session 权限设为 FULL_ACCESS，只开放 `write` 与 `read`；ACT / reasoning OFF，bounded Turn budget；
5. 真实模型必须把固定字符串 `HELIX_FIRST_SUCCESS_V1` 写到当前 Workspace 的 `first-success.txt`，再 read 同一路径；
6. Harness/Room 必须落成 terminal `COMPLETED`，`write`/`read` 各恰好一次并为 `COMPLETED`；写入工具必须自动登记 turn-owned artifact，文件 SHA 与 artifact SHA 一致；
7. setup 保存 Session/model/Workspace/Turn/message/model-call/tool-call/artifact/PID 快照后主动 `Process.killProcess`；
8. verify phase 在新 PID 打开同一 Session，只读验证 model binding、Workspace binding/revision、conversation messages、tool timeline、artifact 与文件 bytes；再等待 2 秒，确认没有新增 Turn/model call/tool call/message 或重复文件副作用。

`run-owned-emulator.py` 为此新增两个通用 runner contract：`--clear-app-data` 在 instrumentation 前清除目标 app data；`--instrument-arg` 现在同样透传给 recovery setup。它仍拒绝借用既有 serial，并在 finally 中只关闭自己创建的 emulator process group。
