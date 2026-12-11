# 内置 Linux 环境默认使用与维护收敛

Date: 2026-10-17
Task: [HXA-305](../../completion-records/HXA-305.md)

## 范围和设计判断

从干净 `main` / `8431718f` 开始。Owner 要求优化 PRoot 设置，并追加 Advanced 默认开启的设计；本轮采用内置能力默认可用、首次获准执行时准备资源。启动应用、打开设置、切换权限模式、发现工具和恢复原任务均不安装、不发起命令。权限模式不会自动提升，也不增加常驻保活或新的启用开关。无本地技能目录；使用已有 CodeGraph 定位并核对当前源码，未引入新框架或依赖。

研究采用点及原始来源见 [HXA-305](../../completion-records/HXA-305.md#一手资料与采用点)：借鉴 Claude Code 使用与诊断分离、PRoot-Distro 区分维护动作和数据影响、Android 设置的状态与次级操作分组。Helix 保留单 APK、私有执行进程、会话/工具授权和 Android 资源限制，不照搬独立运行时下载、发行版管理或命令行直接删除。

## 实现和审查记录

- 设置名称统一为“运行环境”“Linux 运行环境”。概览只展示状态、按需准备说明和“环境详情”；管理页按状态提供准备、检查安装、更新、修复或删除并重新准备。维护、恢复上次环境、删除、开源许可和技术详情折叠展示。离线许可与来源仍随包可查。
- 删除旧 `VerifiedRuntimeStore`、手工验证记录、新基线确认与双重删除入口。当前激活记录、安装清单、版本和必要文件决定状态；显式检查面对实际安装内容，检查失败写回原清单，不能靠旧记录恢复“已准备”。诊断握手仍绑定实际安装与当前包的版本。
- `RuntimePreparation` 对缺失环境的并发首次准备去重，已准备快路径不锁住普通执行。已有损坏/过时环境不自动替换；激活记录丢失而旧安装仍存在时拒绝自动清理，要求明确重置。准备失败如实报告。
- `ProotJobRunner` 在原输入校验、授权和容量接纳之后准备资源，并在启动命令前重新检查原取消/预算。人工终端先占用容量，再准备；失败释放未启动终端的预留。查询、附着与恢复没有接入准备入口，原作业身份与结算不变。
- 维护继续受真实任务/终端占用限制。删除一次确认，取消不改变安装；重装明确内部自装软件和文件不合并、保留一个恢复版本；删除说明内部尚未收取的结果会丢失，已保存会话/工作区文件不删。
- 收尾复查实际复现 Kotlin `File.deleteRecursively()` 会跟随目录链接：在合成环境中删掉了相邻工作区标记，悬空根链接还会被误报已删除。改用不跟随链接的树遍历，覆盖环境删除、安装临时/旧版本清理、作业 payload 和日志清理；删除失败返回失败，扫除列表只报告真正删除的目录。未宣称 PRoot 成为恶意代码安全沙箱。
- 三套语言资源同步；移除“Linux 沙箱”的误称，并明确删除后下次获准使用会重新准备。修正打包来源说明中已失效的“默认禁网/禁止包安装”描述，许可正文未变。

主要改动入口：

| 职责 | 文件 |
| --- | --- |
| 设置概览和维护交互 | 当时的 `ProotRuntimeSection`（见 `e35e75c45:app/src/main/kotlin/com/hilex/app/ui/ProotRuntimeSection.kt`）、[ProotRepairActivity](../../../runtime/proot-app/src/main/kotlin/com/hilex/runtime/proot/app/ProotRepairActivity.kt)及对应三套语言资源 |
| 安装事实与首次准备 | [RuntimeInstallation](../../../runtime/proot-core/src/main/kotlin/com/hilex/runtime/proot/core/RuntimeInstallation.kt)、[RuntimePreparation](../../../runtime/proot-core/src/main/kotlin/com/hilex/runtime/proot/core/RuntimePreparation.kt) |
| 生产执行接入 | [ProotJobRunner](../../../runtime/proot-app/src/main/kotlin/com/hilex/runtime/proot/app/ProotJobRunner.kt)、[ProotTerminalHost](../../../runtime/proot-app/src/main/kotlin/com/hilex/runtime/proot/app/ProotTerminalHost.kt)、[ProotToolModule](../../../app/src/developer/kotlin/com/hilex/app/proot/ProotToolModule.kt) |
| 安装状态与连接诊断 | [ProotRuntimeSupervisor](../../../runtime/proot-client/src/main/kotlin/com/hilex/runtime/proot/client/ProotRuntimeSupervisor.kt)、共享就绪投影及两渠道接缝 |
| 文件清理边界 | [RuntimeTreeDeletion](../../../runtime/proot-core/src/main/kotlin/com/hilex/runtime/proot/core/RuntimeTreeDeletion.kt)、安装清理、环境删除、作业/日志调用方及回归测试 |

保持 0.0.6 / versionCode 1，没有提交、推送、发布或执行后续整体重构。
