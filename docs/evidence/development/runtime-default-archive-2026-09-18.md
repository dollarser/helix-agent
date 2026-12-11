# Runtime 默认资产入口收尾（2026-09-18）

关联 [HXA-193](../../completion-records/HXA-193.md)。本轮不升级或更改 Runtime 二进制锁。

## 根因与修正

默认入口原先从滚动 Alpine 镜像安装所有锁定包。实际复验 `--rebuild-rootfs` 仍退出2：镜像当前只有 `xz-libs 5.8.4-r0` 与 `ca-certificates 20260909-r0`，不能满足旧锁 `5.8.3-r0` / `20260611-r0`。固定包版本与基础镜像 digest 不能让已撤下的仓库内容重新出现。

默认 `scripts/build-proot-assets.sh` 现在使用仓库已发布的 `runtime-assets-20260917` 固定 raw tar，继续校验 `runtime-lock.json` 的 SHA-256、大小及所有 ELF；本地文件和 HTTPS URL 可显式覆盖，覆盖也不绕过校验。CI 调用同一入口，未配置仓库变量也能选择固定归档。`--rebuild-rootfs` 保留显式 Docker 重建，`--generate-lock` 仍走重建；二者不接受归档覆盖，未知参数失败。没有自动切换新依赖、接受新 hash 或从下载失败降级为镜像重建。

这修复的是默认资产准备与可重复安装，不宣称旧包源码重建恢复。未来更新 RootFS 时须恢复包输入供应、更新来源/许可证/锁并重新验收；当前归档下载不构成源码重建证明。下载仍需网络，GitHub 不可用时可显式提供同 hash 的本地归档。
owned-runner 支持显式 `--memory-mb` 和 `--cores`（默认 2048/2），并记录 `emulator-config.json`。
