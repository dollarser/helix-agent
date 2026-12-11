# 实际旧 APK 覆盖升级补验（2026-09-18）

关联：[HXA-193](../../completion-records/HXA-193.md)、[原恢复专项与审查修正](hxa-193-upgrade-recovery-2026-09-18.md)。

## 本次实际链路

旧生产源码为 `03617128`，新生产源码为 `9055438f`。两个独立 worktree 分别构建 developer debug APK；仅向旧 worktree 添加与新版完全相同的 androidTest 源码，不修改旧版生产源码。新增测试不会作为新生产 APK 的代码打包。

新增 `ApkReplacementUpgradeDeviceTest` 通过 `upgradePhase=seed/verify` 分两次执行：

1. 全新独占模拟器安装旧 APK 和旧测试 APK。旧代码通过真实 Room/repository 保存会话、两条消息及 Provider 配置，并保存文件内容；真实 Binder 调用 debug 本地 fixture，产生成功但尚未确认消费的 Runtime Job 与事件结果。
2. 旧代码停止 Runtime，使用旧 codec 写入 PENDING 中断夹具及旧路径验证锚。PENDING 是构造夹具，不声称有真实执行中的外部请求。
3. 拉取设备上实际安装的 APK，校验其 hash 等于旧构建产物。执行 `adb install -r` 替换应用与测试 APK，不卸载、不清除数据；再次拉取 APK，校验为不同 hash 的新构建产物。
4. 新代码验证进程 PID 改变、应用 UID 保持；会话、消息内容、Provider 配置和文件字节不变；旧验证锚仍保留但不激活当前 Runtime。
5. 新 Runtime 通过 Binder 取回旧成功结果；旧 PENDING 记录结算为 `INTERRUPTED`。确认结果后存在持久消费标记，重复对账不再返回事件。

测试仅在专用两阶段 runner 下执行。普通套件未提供参数时明确条件跳过；提供未知参数则失败，不用普通单 APK 测试冒充升级验收。

## 复现

在两个对应 revision 的独立 worktree 中准备同一锁定归档；将本次测试源文件复制到旧 worktree 的同名 androidTest 路径，再分别构建：

```bash
HELIX_ROOTFS_ARCHIVE=<锁定归档> ./scripts/build-proot-assets.sh
./gradlew :app:assembleDeveloperDebug :app:assembleDeveloperDebugAndroidTest
```

新 worktree 中执行，AVD 必须专用，端口必须未占用，输出目录必须不存在：

```bash
bash scripts/debug/2026-09-18/run-apk-upgrade.sh <旧worktree> HelixApkUpgrade_API29_20260918 5670 build/apk-upgrade/api29-final
bash scripts/debug/2026-09-18/run-apk-upgrade.sh <旧worktree> HelixApkUpgrade_API36_20260918 5672 build/apk-upgrade/api36-final
./gradlew spotlessCheck detekt :app:assembleDeveloperDebugAndroidTest
bash scripts/check-all.sh --source
git diff --check
```

runner 复用 `run-owned-emulator.py`，拒绝现有 serial，自启独占进程，并在 finally 仅关闭自有进程组。不提交二进制、真实用户数据或机器路径。

- 本次是实际同签名开发包的源码版本替换，不是 versionCode 递增、正式发行签名、签名轮换或商店升级验收；后者仍属于 HXA-122/121。
- 仅证明选定 `03617128 → 9055438f` 路径。两版未改变这里使用的 Runtime codec/数据库 schema，不外推为所有历史格式迁移通过。
- 成功 Job 经过真实旧版 Binder/持久化，但模型输出来自 debug fixture；没有调用真实订阅账号。中断 Job 与旧锚是旧版序列化夹具。
- 不修改产品行为、不重做已有 Runtime 架构，不触碰日常真机或其他执行者的模拟器。
