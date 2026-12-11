# HXA-129：Connector 安装与会话来源验收

日期：2026-09-23。分支 `codex/hxa-129-connector-lifecycle`，开发基线为本地 main `72d1c4ca`。ADR 接受提交为 `d299dd82`，实现提交为 `f2f1ec5e`。本记录为本地实现验收，不代表 main 整合、推送或远端 CI。

## 已验证的实现边界

- Room schema 26→27：`connector_installations` 是唯一安装提交事实；另外保存 Skill 独立归属、会话选择、旧 JSON 导入标记及受管理端点 ID。端点 ID 保留用于拒绝旧 schema 和幂等清理，不是多阶段事务日志。
- 候选 Skill 是不可变文件，只有已提交来源才可用。复用 SkillRepository 的互斥锁保护准备至提交期间的快照引用；清理在锁内重新检查独立归属，避免独立安装与包清理的竞态。
- Room 发布核对预期 revision；同身份同 hash 幂等返回。旧版本在提交前保留，提交后的清理失败不撤销新版本；清理状态可见并能重试。进程死亡遗留的本次安装暂存目录也会清理。
- 端点只在 URL、认证要求与外来认证配置指纹一致时复用原 ID。仅保存配置摘要，不保存原始认证字段；外来认证材料不作为登录状态导入；变化端点使用新 ID、重新配置。仍在执行的 MCP 调用持有引用，结算前不删除其配置与 Secret。
- 会话选择与新会话默认值独立；fork 复制选择快照，更新保留身份，卸载后的选择保持不可用，新安装不按名称继承。Skill 读取使用可信 `ExecutableToolCall.sessionId`，MCP 曝光、Dispatcher、连接前与发送前共同检查来源。
- `tools/call` 前最后一次检查是本地发送准入点。关闭先完成则拒绝/取消；发送准入先完成则按原绑定结算。它不保证用户关闭后网络绝不会再发出字节，也不撤回远端效果或删除历史。
- 旧 JSON 只导入一次；无法证明包专属的旧 Skill 保留独立归属。旧市场记录只有来源为 MARKETPLACE、名称和当前内置目录内容 hash 精确匹配时才认领市场身份；其他旧记录保留原安装身份，可手动替换，不按名称猜测。
- UI 提供会话选择、默认集合、配置入口和文件更新；更新显示 hash、组件数量变化、可用的版本标签及作者说明。标签最多128字符，说明最多2048字符；没有说明时明确显示缺失。不提供代码 Diff 或版本历史浏览器。

## 命令与结果

环境为 Java 17 和已配置的 Android SDK。重型工作通过共享 host slot 串行。

```sh
python3 scripts/with-host-slot.py -- ./scripts/check-all.sh --all
python3 scripts/with-host-slot.py -- ./gradlew spotlessApply \
  :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest \
  :core:storage:assembleDebugAndroidTest :extensions:skills:test detekt
python3 scripts/with-host-slot.py -- python3 scripts/accept-hxa-129-connectors.py \
  --output build/hxa129/matrix-r2
```

专用 runner 复用 `run-owned-emulator.py`，拒绝已有 serial，冻结 APK 与 SHA-256，记录 owner PID，并在 finally 关闭拥有的进程。`connector-install-recovery-followup.py` 在同一独占模拟器依次执行 preparing、before-commit、after-commit 三次实际 App 进程强杀；下一次 instrumentation 断言新 PID、旧或新完整安装、凭据、选择、Skill 读取和暂存清理。

## 关键故障证据与限制

专项用例覆盖 ENOSPC 异常注入、SQLite 更新触发器强制写失败、提交响应丢失后的幂等重试、预期 revision 冲突、目标/认证变化、两包共享与独立归属、两类快照引用竞态、默认复制、fork、删除级联和重开数据库。ENOSPC 是确定性注入，没有实际填满物理设备存储。

MCP 发送测试使用真实本地 HTTP/JSON-RPC 协议往返，但显式给测试服务注入 Advanced LAN permit；不表示 consumer 产品开放了 LAN。验证连接前关闭时零连接、连接后关闭时零 tools/call，以及发送后卸载仍能结算且延后清理 Secret。待审批测试走真实 Dispatcher、broker 和 Room，批准旧卡片后断言 TOOL_DISABLED、执行次数为零、历史保留；不依赖远端账号。

前三轮分别发现 Skill 移除留下空 hash 目录导致重装失败、协议 fixture 使用了不支持的 HTTP 导入格式、端点 ID 超过64字符。生产问题已修正；协议 fixture 单独替换为显式 LAN 测试配置，不放宽导入规则。
