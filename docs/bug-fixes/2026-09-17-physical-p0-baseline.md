# Bug Fix: API35 真机 P0 基线收尾

Status: fixed
Date: 2026-09-17
Related HXA: HXA-094, HXA-095
Affected modules: app, tools/framework

## Problem

API 35 真机的 Goal、工具审批与存储权限路径存在下述问题。

## Impact

失效 Goal 可能无正常错误反馈；排队取消的工具可能进入审批。

## Root cause

- 失效 Goal：绑定不存在的 Goal 时，先插入控制行触发 Room 外键异常，绕过正常领域错误反馈。绑定前解析 Goal，使调用方正常展示阻塞，且不创建 Turn、控制行或模型请求。
- 内置 METADATA 被效果分类器误归为设备修改，触发意外审批。修复为闭合内置元数据空外部效果；Policy 的模式、来源及会话约束仍先执行。
- 调用在排队时已经取消，却先进入审批 Broker，可能等待无意义审批。schema 校验后即检查取消并持久结算，执行前取消复检仍保留；JVM 断言无卡、无 proof、无执行。

- 真机存储权限需分普通拒绝、授予、重启撤销三阶段；包级 AppOp 不能覆盖现有 UID 级 allow，脚本分别保存、切换、恢复两级值。OEM 不给 shell 管理 AppOps 权限时，仅使用用户已批准的本 App Root 身份调整本 App 的这一项权限。
- HXA-194 已提交基线的命令投影拆为输入事实、状态计算与输出展示，补损坏归档/未知/过期/失败回归。

## Fix and invariants

`32788bf8` 将 `codex/hxa094-095-acceptance` 的 `1daac902` 合入 main。覆盖的旧 Root WIP 已单独保存到 Git stash；无关 PRoot 网络探针与并行 HXA-202 改动保持原状。未 push。

## Alternatives considered

不恢复单轮 Goal 行为，不删除失败测试，不授予全局系统权限，不让模型或测试自动批准意外工具操作。

## Regression verification

在 OEM 设备上从 Helix 启动自有测试辅助 Activity，检查真实 App Root 工具链、Plan 生产管线、工具回填与存储。runner 先检查锁屏，临时亮屏设置在 finally 恢复，保留安全锁屏。

使用 `run-device.py <serial> full` 和 `run-device.py <serial> storage` 分别检查常规路径、授予态与新进程撤权。

## 批次 A 整合

- 用户在批次 A（202→194→203）完成后授权合回 main。本轮以 main `99ea39c7` 与修复分支 `8a923ca9` 为整合基线；本地整合，不 push、不发布。
- 保留 main 的 HXA-194/203 命令详情、产物交付与导航实现，命令投影沿用 `CommandResultFacts`。P0 的边界回归独立为 `CommandResultBoundaryTest`，保留 main 原有 `CommandResultProjectionTest` 全部用例。
- 保留 P0 的 Goal/Runtime/存储测试隔离与恢复修复；TaskJourney 合并双方的独立种子、列表滚动及取消观察同步修复。归档读取按已知异常分类记录，不吞掉任意异常。
- main 的并行会话投影、文档研究与未跟踪脚本不属于本次整合范围，保持原状。
用 `run-batch-a-matrix.sh` 检查 ArtifactDelivery、CommandExecutionDetails、CommandResultBrowse 与 TaskJourney；TaskJourney 在落盘后另设真实进程死亡准备阶段。

## Residual risk

OnePlus API35 的本地功能证据不替代其他 OEM、24 小时长稳、真实外部账号或发行验收；专用 soak 的 JUnit 返回不代替其宿主结算文件判定。

## Related records

- [Root 生命周期](../completion-records/HXA-094.md)
- [Root 工具](../completion-records/HXA-095.md)
- [当前状态](../development/status.md)
