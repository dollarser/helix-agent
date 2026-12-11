# M9 Accessibility 与 Root 的验证边界

快照时间：2026-09-05。

M9 分别在 JVM、专用模拟器和 rooted 物理设备上验证状态机、Android 接线与真实授权生命周期。

| HXA | 实现与检查方法 | 专项边界 |
| --- | --- | --- |
| 090～093 | Accessibility Service/session、snapshot/token、token-only action 与恢复边界 | 需单独核查 OEM 行为 |
| 094 | libsu 6.0.0 `core`/`service`、JitPack exclusive content、checksum/notice/lock 与 ADR-RUNTIME-004；在 rootless AVD 检查未获 Root 的路径 | 专用 rooted 物理设备验证拒绝、授权、撤销/失权与 RootService crash |
| 095 | 五个高层只读工具、短时 RootSession、developer-only 接线；单测检查 scope、失权、超时及 Secret 隔离 | 在真实 `su` 授权后验证 file/package/process/log、scope 与 RootService crash |
| 096 | 产品必要性检查完成：当前没有任意 Root shell 的明确产品需要，因此保持不实现；APK 边界脚本禁止 `root.exec` 静默进入 developer Tool Registry | 若未来出现明确需求，必须重新评审并单独授权，不能沿用本检查点自动实现 |
| 097 | `android-ui-task` 内置 Skill 与九个 `ui.*` Tool 已接 developer App；只组合 HXA-091～093 的 session/snapshot/token/action | Skill 不授予 Accessibility、不启动 session、不改变 allowlist；真实 OEM/物理设备不在本轮证据内 |

## 已固定的产品边界

- consumer flavor 的 Root/Accessibility 模块均为空实现；developer flavor 才注册对应工具与设置入口。
- Root 只有 `root.status`、`root.file.read`、`root.package.info`、`root.process.list`、`root.log.read`；执行目标为 `LOCAL_ROOT`，其中四个读取必须绑定当前短时 RootSession。没有通用命令字段、Secret 字段或 `root.exec` descriptor。
- RootSession 只能由用户在已授权且 RootService 已连接后启动；10 分钟空闲到期、60 分钟硬上限、时钟回拨、失权、Binder 丢失与用户停止均 fail closed。文件读取只接受用户选择的 opaque scope ID 加相对路径，并拒绝根目录和固定敏感路径。
- AutomationSession 只能由用户在系统 Accessibility 已显式启用、目标包进入 allowlist 后启动；`ui.snapshot/find/wait` 与 token-only action 复用既有 package/window/generation/fingerprint、敏感界面、预算、暂停和停止契约，schema 不含坐标。
- `android-ui-task` 每次动作前取得 snapshot，仅使用 opaque node token，动作后重新 snapshot；package/window 变化、过期 token、checkpoint、敏感界面、断连、失败和用户停止均立即暂停或结束。

## 验证方法

- JVM/构建质量：`spotlessCheck`、`detekt`、Root/Automation/Skill/Policy/Framework/App 双 flavor 单测、App 双 flavor assemble、PRoot/CLI Runtime assemble。
- 边界脚本：`check-docs.sh`、`check-i18n.sh`、`check-lockfiles.sh`、`check-secrets.sh`、`verify-adr.sh`、`verify-variant-boundaries.sh`；最后一项同时检查 consumer 无 libsu/Root/Accessibility 内容及 developer APK 无 `root.exec`。
- 专用模拟器：`Helix_M9_API_29` 与 `Helix_M9_API_36` 上的 Root rootless、Automation fixture 和 App developer 全量 instrumentation。
- rooted 物理设备入口：HXA-094 使用 `tools/root/scripts/run-hxa094-rooted-matrix.sh` 分别验证 deny/grant；HXA-095 使用 `tools/root/scripts/run-hxa095-rooted-tools.sh` 验证高阶读取、scope 逃逸拒绝与 RootService crash 后 session 失效。脚本检查物理设备身份、API 34+、主 ABI 和 Root manager 版本。
