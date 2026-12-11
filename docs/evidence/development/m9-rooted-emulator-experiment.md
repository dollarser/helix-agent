# M9 rooted Android Emulator 工程实验

## 判定口径

- `adb root` 只改变 adbd/shell 身份，不证明应用 UID 获得 Root。
- 合格实验必须由应用内 libsu 请求经过 Root manager policy，能区分 deny/grant/revoke，并启动
  非 daemon RootService。禁止用 `adb shell su 0` 或 Root policy 数据库写入注入结果。
- AVD 用于验证模拟器上的 Root 工程路径。rooted arm64/API 34+ 物理设备上的
  grant/deny/revoke/loss、RootService crash 与高阶工具仍是正式门禁。

## 可重复环境与供应链

| 项目 | 实验设置 |
| --- | --- |
| AVD | `Helix_Verification_Root_API34`，每次 `-wipe-data -no-snapshot-load -no-snapshot-save` |
| SDK package | Android 34 的 default arm64 系统镜像。分别记录 SDK catalog 和已安装 `source.properties` 中的 revision |
| 系统 | AOSP `userdebug/test-keys` 镜像 |
| Root | 官方 Magisk `v30.7` / 30700，tag commit `e8a58776f1d7bdf852072ad0baa6eceb9a1e4aac`，GPL-3.0 |
| 官方 setup | 使用固定 tag 的 `build.py emulator <APK>`，核对 APK 的 release asset digest 与该提交下的 setup 脚本来源 |

Magisk v30.7 tag/commit 未签名；GitHub release API 的 asset digest只能固定已接受 bytes，不能证明
签名发布身份。源码和 APK 仅放临时目录，不提交。未使用已归档第三方 `rootAVD`、共享 patched
image、外来 `su` binary 或现有日常 AVD。官方 setup 是临时安装，AVD 重启后必须重新执行。

AOSP 镜像自带的 `su` 与 `adb root` 只能说明 shell 的能力。Magisk setup 后执行 `adb unroot`，
再由 Helix 测试 APK 发起 libsu 请求，观察请求是否由
`com.topjohnwu.magisk/.ui.surequest.SuRequestActivity` 与 manager policy 处理。

## 撤权缺口与建议修复面

最小复现 fixture 为 `hxa094ExpectedRoot=revoked`：先由 Root manager grant，使 libsu shell 与
RootService 连接；再在 manager UI Revoke；测试等待 `RootGrantState.LOST`。实测 manager 删除了
后续 policy，但现有 cached shell/RootService 未退出，`Shell.isAppGrantedRoot()` 仍为 true。

建议在独立生产修复任务中检查 `LibsuRootAccessDriver.cachedGrant()` 是否能代表活跃授权、manager
撤权是否需要 RootService 侧周期/逐事务校验或 manager-compatible loss signal，并保持“不自动重绑、
不盲目重放”。物理设备须重复同一最小复现，核对既有连接是否失效。

后续结构性修复在 App 离开前台时主动销毁已建立的 libsu shell/RootService，并把 `GRANTED` 转为
`LOST`；`REQUESTING` 保持不变，避免切到 Root manager 完成首次授权时自我取消。

## 专用入口

- `tools/root/scripts/run-hxa094-rooted-emulator-experiment.sh`
- `tools/root/scripts/run-hxa095-rooted-emulator-experiment.sh`

两脚本明确拒绝物理设备；原有 physical-only 脚本的 emulator 拒绝门禁未修改。
