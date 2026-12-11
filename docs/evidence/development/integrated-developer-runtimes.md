# HXA-193 Developer 单 APK Runtime 设计与构建

决策记录：[ADR-RUNTIME-001](../../adr/runtime/001-execution-domains.md)（accepted；用户授权，不代表实现验收）。

## 重构时的职责划分

- `runtime:cli-app` 与 `runtime:proot-app` 改为 Android library，保留模块路径、自己的实现与测试；`app` 仅以 `developerImplementation` 链接。
- 主进程拥有 UI、Agent、Policy/Approval 和 Room 恢复；`:subscriptions` 拥有订阅协议、登录/网络设置和 vault；`:proot` 拥有 RootFS、执行、停止通知和 journal。Runtime 启动不会初始化主 AppContainer 或执行主数据库恢复。
- 两个私有进程共享 host UID；Service/Activity/Receiver 全部 non-exported。输入快照和环境筛查仍在，但不再宣称离线或主数据/凭据隔离。QuickJS 保留 isolated UID。
- 设置直接打开内置页面，删除子 APK 嵌入、安装器 Activity/FileProvider、安装权限和额外 launcher。历史安装包签名策略的纯函数回归保留，不作为现行安装路径。
- `code.linux.run` 升为 v2，描述和审批卡同步新边界；审批绑定包含工具版本和完整安全描述，旧 v1 精确授权不能用于 v2。L2 逐次审批、Advanced gate、取消、结果校验与持久结算保留。
- 客户端绑定当前 Context 的 package，并验证私有组件存在/启用/进程；不会尝试旧包或回退执行器。PRoot 验证锚改用新文件名，有效旧锚不激活新环境，也不删除旧锚。旧 journal 查询无匹配时保持 unknown，重复 ID 不重新执行。

## 迁移与构建

应用 ID 保持 `com.helix.agent.developer`；旧主数据库、产物和历史不搬迁。旧 companion 的 OAuth/Keystore 数据不读取、不复制，用户在内置页面重新登录；RootFS 重新初始化并验证。旧 companion 中的未对账结果须由用户核查，不能自动重跑。不会自动卸载或清除旧应用。

developer 构建前现在检查必要制品存在及 RootFS 与 lock 匹配，consumer 无此任务依赖。新工作树必须先运行 `scripts/build-proot-assets.sh`，不能靠缺失 payload 的 APK 冒充完整版本。脚本补齐可执行位、Linux 的 bsdtar 解包、Docker digest 引用和失败诊断；可用 `HELIX_ROOTFS_ARCHIVE` 提供已有 raw tar，哈希验证在解包前执行，且禁止借此生成新 lock。

CI 在 arm64 Linux 准备锁定资产，传给 APK 构建阶段复核。上游滚动索引可能移除锁定版本；通过 `HELIX_ROOTFS_ARCHIVE_URL` 提供匹配的归档，或恢复原包快照，继续按 lock 校验。

从仓库根目录执行。设备专项另设 `AVD` 为独占测试 AVD 名称、`PORT` 为可用模拟器端口、`OUTPUT` 为忽略的 build 目录下尚不存在的子目录。

```bash
HELIX_ROOTFS_ARCHIVE=/path/to/locked-rootfs.tar ./scripts/build-proot-assets.sh
./gradlew :app:assembleConsumerDebug :app:assembleDeveloperDebug :app:assembleDeveloperDebugAndroidTest :app:assembleConsumerRelease :app:assembleDeveloperRelease
./gradlew :app:testConsumerDebugUnitTest :app:testDeveloperDebugUnitTest :runtime:cli-app:testDebugUnitTest :runtime:cli-client:testDebugUnitTest :runtime:proot-app:testDebugUnitTest :runtime:proot-client:testDebugUnitTest
./scripts/check-all.sh --source
./scripts/check-all.sh --artifacts
python3 scripts/verify-integrated-runtime-apks.py --build-type release
python3 scripts/verify-integrated-runtimes.py --avd "$AVD" --port "$PORT" --output "$OUTPUT"
./scripts/check-all.sh
```

## 后续责任

- 发行/CI：流水线代码已接入，发布锁定 RootFS 归档并配置 `HELIX_ROOTFS_ARCHIVE_URL`（或恢复原包快照），然后跑远端 CI；可以按所有者授权升级RootFS依赖，但必须完成来源、许可证、hash和设备验证后更新lock，不能只重算hash掩盖缺包。另配置最终单 APK 发行签名，验证升级、安装体积与发行渠道要求。
- 后续若要求执行不可信脚本同时隔离主数据/订阅凭据，需要新的隔离底座/ADR；不能把同 UID 私有进程包装成安全沙箱。

## 前序：2026-09-10 独立组件安装器

单 APK 重构前，Developer 曾把 Subscriptions/PRoot APK 内嵌到主包，经独立 FileProvider 交系统安装确认；校验固定包名及同一非空签名，不静默安装、清数据或自动绑定。三包 Release 必须先使用相同签名，仅补签主包不足以签好内部 APK。Consumer 不带组件与安装权限。该路径后来由本记录的单 APK 方案删除，不是当前安装指导。
