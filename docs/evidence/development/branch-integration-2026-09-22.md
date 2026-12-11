# 2026-09-22 分支整合与后续计划

## 整合范围

本次用户授权合并新开发分支到 main、收敛并规划后续；未发布，也未推送。

- 本地 main 从 c36d556b 快进至 6d9ce5f2，纳入 marketplace d5dc51ac 与 Connector 设计两次提交。
- 合并 session-fork dc560ac8 得到 8bd2d177，包含压缩 5c2a11df、fork 98b904b5 和后续交互需求。
- 三语 strings、完成索引和 roadmap 的追加冲突保留双方条目；运行代码无文本冲突。
- acceptance-199-206、hxa-126、small-model-preparation 已是 main 的祖先，不重复 cherry-pick。v0.0.1 为历史版本，不合回现代主线。
- 所有 worktree 检查均无未提交改动；保留分支及 worktree，不删除验收日志或产物。

入口：`scripts/debug/2026-09-22/accept-branch-integration.py`，复用 owned runner 和严格结果收集器，覆盖 Marketplace、Connector、fork、压缩及 Goal；只使用本轮独占模拟器。

```sh
./scripts/check-all.sh --all
./gradlew :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest
python3 scripts/debug/2026-09-22/accept-branch-integration.py --output build/branch-integration-20260922/devices-3
```

## 收敛中发现并修复的问题

首次设备入口配置了超出 runner 允许范围的端口，在启动前被拒绝；修正为 5740 起的合法偶数端口，保留 `devices/` 启动日志。

修复限定在 MarketplaceService：安装已解析包时绑定目录目标名称及 MARKETPLACE 来源，继续复用原 MCP 解析与 hash。补充全部内置远端条目的身份、查找、幂等安装及卸载回归；不改变通用导入协议，不声称解决 HXA-129 的独立稳定身份、历史错误记录迁移或原子替换。失败原始证据保留于 `devices-2/`；最终重新构建并验收的证据独立存于 `devices-3/`。

## 下一步及边界

当时安排的后续顺序为：214 发送/草稿/停止 → 129 安全替换与会话启停（先接受 ADR）→ 215 编辑重发 → 216 排队/转向 → 217 请求清单。后三项也需对应设计接受。

129 已确认存在先卸载再安装的失败窗口，但本轮只整合已有代码和计划，不把待开发修复写成已完成。设备/账号条件项继续独立：199 物理专项、196 真机、125/126 真实服务、190 真实订阅和发行门禁。206 历史验收不覆盖本轮新增功能；本轮定向回归也不冒充全产品或真实服务验收。
