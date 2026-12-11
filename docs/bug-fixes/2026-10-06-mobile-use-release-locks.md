# Bug Fix: Mobile Use 依赖迁移遗漏 Release 锁配置

Date: 2026-10-06
Status: fixed
Related HXA: HXA-244；所有者要求修复 GitHub CI

## Problem

GitHub Android CI 的 Release 分析与构建无法解析依赖。外层异常为 configuration cache 的 DefaultProvider 序列化失败，内层实际失败是 `:extensions:mobile-use:releaseCompileClasspath` 解析违反依赖锁。

## Impact

完整 Release lint/构建无法进行，Debug 局部通过不能代表 CI 通过。没有证据表明需要清空用户数据、禁用配置缓存或放宽依赖校验。

## Root cause

Mobile Use 与宿主 device-access 的依赖迁移后，仅更新了部分 Debug 配置锁。Release 缺少原有固定版本的 Shizuku 13.1.5、libsu 6.0.0 和 annotation 1.7.0；部分测试 lint 配置也未同步。配置缓存尝试保存依赖解析结果时包装了底层锁错误。

## Fix and invariants

通过现有全项目 dependencies/--write-locks 流程重新解析，只更新 `extensions/mobile-use/gradle.lockfile` 和 `tools/device-access/gradle.lockfile` 的配置归属。没有升级依赖、删除版本锁、禁用检查、修改 CI 为 Debug-only 或跳过 Release。

依赖解析通过后，完整 lint 暴露权限 UI 的 InlinedApi 错误：API29 路径引用了 API30/33 的权限名或设置动作。后续修复在权限清单、应用可见性检查、全部文件权限检测和设置回调处添加实际 SDK 判断；旧系统回退应用设置。保留 minSdk 29，不屏蔽 lint。该问题此前被更早的依赖解析失败挡住，Debug 编译也不能替代 lint。

APK 边界检查还包含 `SubscriptionNetworkSettingsActivity` 的过期存在断言。该页面已随全局网络配置统一而删除；将断言更新为禁止旧页面重新打包，不恢复废弃入口，其他组件隔离与渠道边界检查保留。

本地继续执行 Release APK 检查发现资源读取硬编码 `res/xml/...`，不适用于 Release 缩短后的资源文件名。网络与无障碍 XML 改为按编译资源表的名称解析打包路径；缺失、重复、异常路径或额外配置均报错，内容和引用身份检查继续执行。补充 Debug/Release 路径及拒绝分支的主机回归测试。

## Alternatives considered

重跑 CI 或清缓存不能补齐提交中的依赖锁。手改锁容易漏掉传递依赖和 lint 配置，因此使用仓库已有生成/复验流程。

## Regression verification

用 `scripts/check-lockfiles.sh` 重复解析以检查锁文件稳定性。分别运行 `scripts/check-all.sh --analysis`、`--tests-build`，覆盖 API 检查、配置缓存和 APK 边界；用对应提交的 CI 核对远端环境。

## Residual risk

此次仅处理依赖解析与主机 CI，不增加设备、真实模型、发行签名或 OEM 验收。后续模块依赖调整必须同步验证全变体配置，不能只运行局部 Debug 构建。

## Related records

- [原失败运行](https://github.com/dollarser/helix-agent/actions/runs/37336349390)
- [CI 说明](../development/verification-matrix.md#history-ci)
- [主机与设备边界](../development/verification-matrix.md)
