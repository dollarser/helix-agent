# Harness 阶段 1：内容与应用命令 checkpoint

日期：2026-10-24。起点为 v0.0.7 发布记录提交 `55eb9579`；本记录随对应重构源码本地提交，不改发行标签或附件，不推送。它不是完整 HXA-287 或发行验收。

## 实施边界

- 扩展贡献必需指导、Skill 目录和原子激活内容的版本化事实；删除旧 `instructions()` 聚合和插件名称特判。内置帮助资格来自可信登记，导入元数据不授予资格。
- App 的 `application/context` 映射事实，`infrastructure/prompt` 提供打包模板。唯一 Core ContextCompiler 按实际历史、schema、图片、输出预留和校准共同选择完整可选项；保留必需指导与激活正文/参数，不切碎合法调用历史。受控读取提示只引用当前实际可调用工具。
- 记录实际发送 SYSTEM 内容的身份，包括摘要请求；省略、来源、版本、读取提示和成本可审计，正文及激活参数不进入审计。修复 Room 旧分支跳过摘要身份记录的问题。
- `application/agent` 的提交命令真正拥有准备、原准入与启动接线；普通提交、队列和恢复检查使用同一入口。停止命令保留持久化后发信号、原 live owner 和物理退出边界。不存在“缺少会话就使用当前页面”的回退。
- Goal 应用协作者及配置 fingerprint 随职责迁移，当前消费者和测试/runner 引用更新；旧路径删除，不保留转发别名。归档、Provider/model 在准入事务内重验；拒绝为类型化事实，由 UI 本地化。

仍由既有 Engine/Room 负责事务、终态与恢复；ChatToolCalls/Settlement 的展示接缝、TurnCoordinator 的运行/持久化混合和完整 Engine 宿主依赖尚待 HXA-287 B/C 收敛。当前不声称仅迁目录就完成中立化。Memory 前缀策略未替换，293-B 实验未执行。

- 新增源码依赖检查：Core 不导入 App/Android/Room，插件贡献不导入 App/Core 编排，已迁应用目录不导入聊天页面、Compose/UI 或模板基础设施；旧应用路径无转发壳。它是源码导入检查，不代表进程隔离或完整域迁移已证明。

## 后续与边界

按 HXA-287 继续分离原子持久命令、运行协调与 UI 投影，再迁完整 Engine/driver；不能将原事务 callback 原样暴露到 Core 或新建第二 owner。`core:storage` 当前仍是 Android/Room 基础设施，物理目录重组随真实端口收敛，不借此清数据。
