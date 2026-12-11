# 远端 CI 与 Runtime 资产复核

日期：2026-09-17。关联 [HXA-193](../../completion-records/HXA-193.md)。此记录区分历史失败、修正、已通过的远端复验与剩余验收，不关闭 HXA。

锁定的 setup-android action 的 [action.yml](https://github.com/android-actions/setup-android/blob/40fd30fb8d7440372e1316f5d1809ec01dcd3699/action.yml) 默认 packages 为 `tools platform-tools`；[源码](https://github.com/android-actions/setup-android/blob/40fd30fb8d7440372e1316f5d1809ec01dcd3699/src/main.ts) 对输入分词、过滤空项后逐包安装。两个 job 显式配置 `packages: ""`，只由原有后续 sdkmanager 步骤安装所需 platform/build-tools/platform-tools。没有跳过 SDK license、资产门禁或 APK 检查，也没有升级 action。

现存锁定 raw tar 大小137287680字节，SHA-256为 `674aa3ac68200bfe67b01964573fce2c6780c726fe23ca640e998337cf47f509`，与 runtime-lock.json 一致。优先交付已有锁定归档并设置现有 `HELIX_ROOTFS_ARCHIVE_URL`，可保持已验收 Runtime 字节不变；若选择依赖升级，则必须另做 lock/许可证/设备验证，不以修改 hash 掩盖来源问题。

所有者随后授权推送验证。修复分支 `codex/ci-sdk-bootstrap` 已推送；[锁定资产预发布](https://github.com/dollarser/helix-agent/releases/tag/runtime-assets-20260917) 提供上述 raw tar、runtime-lock 与来源/许可证说明，不是应用发行。`HELIX_ROOTFS_ARCHIVE_URL` 配置为该版本固定资产地址，下载仍经过原有 hash 与 ELF 门禁。当前快照记录到远端准备完成，CI最终结果以修复分支的实际 Actions 为准，不预先声明通过；HXA-193 升级恢复和其他设备验收仍独立开放。

现为macOS增加显式安装/检查ripgrep的步骤，不改Secret检查或将缺工具视为跳过。远端完整验证仍须在后续运行通过；不同宿主的ELF扫描计数不冒充相同文件遍历行为，归档身份以一致的SHA-256为准。

项目已固定CMake 3.31.6与NDK 28.2.13676358，原workflow却只装platform/build-tools，依赖开发机或runner预装工具。当前SDK可用包列表再次确认该版本存在；workflow改为显式安装并在测试前检查可执行文件和NDK元数据，不改项目版本、不移除ABI或跳过原生构建。完整远端结果仍按后续运行判定。

原夹具用150ms/20ms sleep制造完成乱序，繁忙runner不保证线程在该窗口内启动/完成；RecordingSink又以非线程安全MutableList接收并发事件。修正仅限测试：首调用等待其余两次审计记录完成的CountDownLatch，记录器改用CopyOnWriteArrayList。保留并加强断言：实际结算顺序必须2→3→1，而返回结果仍1→2→3；有界等待防止回归造成挂死。不修改生产调度器、不删除测试或增加忽略规则。

[PR #1](https://github.com/dollarser/helix-agent/pull/1) 已合入远端 main，合并提交 `036171286a87a9874ed69d3152c26b09d773ed0f`；合并树与上述已验证 head 一致。本地 main 与批次 B 开发基线均已同步。main push 触发的独立运行按 Actions 实际状态记录，不把 PR 运行称作 main 运行。

HXA-193 仍保留升级后数据/结果/验证状态恢复，以及默认滚动镜像无法按旧锁重建的边界。固定归档下载准备通过不等于源码重建通过；真实账号、真机长稳和签名发行也未由本轮关闭。
