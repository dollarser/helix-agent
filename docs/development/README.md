# 开发控制面

本目录只保存**当前代码/产品开发控制面**，不是历史证据库。HXA 主要记录实现、重构、修复、迁移、验证和发布类开发工作；纯文档整理、索引重构或 Research 综合不单独创建 HXA。

- [status.md](status.md)：当前实施事实、开放条件和后续设计依赖，不替对话选择任务。
- [候选需求与待裁决索引](candidate-decisions.md)：区分接受范围、已实现基础、未启用功能和进入开发条件；不维护第二份计划。
- [roadmap.md](roadmap.md)：按工作类型列出开放范围的 HXA 索引；分类不是实时排期。
- [tasks/](tasks/)：尚未完成的 HXA 规格，包括实施、外部依赖、发行和未来范围；登记不等于当前执行。
- [implementation-guide.md](implementation-guide.md)：按需开发/交接参考。
- [个人工程手册](engineering-playbook.md)：所有者开发偏好、决策方法与可追溯案例；跨项目复用的解释性资料，不替代 AGENTS、有效 ADR 或当前任务。
- [context-navigation.md](context-navigation.md)：复用 CodeGraph 定位结构与关联，结合精确搜索、当前源码和 Git 差异按需读取；不维护平行导航或资料包系统。
- [开发原则与后续推进策略](feature-refactor-strategy.md)：有限基础收敛、功能取舍、停止条件与评审参考，不规定当前任务步骤。
- [verification-matrix.md](verification-matrix.md)：公共主机、构建、设备验证规则。
- [environment.md](environment.md)、[设备配置](device-setup.md)、[ci.md](verification-matrix.md#history-ci)：主机环境、本地设备操作参考与 GitHub CI 边界。
- [Agent Eval](agent-eval.md)、[产品基线的比较口径](agent-eval.md#公共-benchmark-与产品基线的分工)：证据字段、比较方法与固定系统测量口径。
- [内测清单](internal-pilot.md)：用户任务、独立结果核验与反馈记录。
- [插件作者指南](plugin-authoring.md)：当前组件支持范围、统一诊断和三种生产路径样例；不承诺外部宿主完整执行语义。
- [发行就绪条件](release-readiness.md)：非重构收口、外部输入与发行依赖，不维护第二份当前状态。

本目录维护当前工作范围和可复用的方法。方案研究归入 `../research/`，阶段运行输出放在本地忽略的 `build/`。

当前设备规则以根 `AGENTS.md` 与 [verification-matrix.md](verification-matrix.md) 为准：GitHub CI host-only；当前开发任务内的项目模拟器操作与日常覆盖安装按 AGENTS 的预授权范围执行，真机仍须当前任务明确授权，外部服务按其独立授权边界处理。

## Git 跟踪与留存

| 材料 | 处理方式 | 判断依据 |
| --- | --- | --- |
| 生产源码、资源、有效测试、测试夹具、CI/构建脚本 | 跟踪 | 能构建、验证或维护当前契约；测试缺少普通调用方不表示无用 |
| Gradle Wrapper、版本/依赖锁、校验元数据、许可文本 | 跟踪 | 固定可复现输入，不能当下载缓存删除 |
| 构建明确引用的 vendor 资产 | 按现有批准的资产/许可规则跟踪 | 例如 FFmpeg ZIP 是构建输入；禁止全局忽略 ZIP/JAR 来掩盖来源或漏掉依赖 |
| 当前 ADR/HXA、发布身份与材料、缺陷机制和研究依据 | 跟踪 | 保留产品决定、开放条件与可复用的方法 |
| 固定 UI 参考图、JSON/JSONL 夹具 | 按用途跟踪 | 设计输入和可重跑的测试夹具按各自用途维护 |
| APK/AAB/APKS、构建目录、堆转储、缓存、机器配置、凭据 | 忽略，不提交 | 可重建产物或本地敏感状态；凭据不能因需要复现而提交 |
| 一次性源码改写器、临时诊断脚本 | 默认本地保存，按用途决定是否晋升 | 放入 `scripts/local/debug/YYYY-MM-DD/` 统一忽略；有复现价值且可移植的 runner 才纳入跟踪 |
| 本地历史脚本及其恢复清单 | 统一忽略 | 按日期归入 `scripts/local/debug/YYYY-MM-DD/`，本地归档和详细清单也放在 `scripts/local/` |
| 本地历史文档 | 统一忽略 | 放入 `docs/local/` |
| 工作树恢复包、真实模型原始结果、唯一失败轨迹 | 忽略，但不自动删除 | Git 无法恢复这些资料；需确认保留价值、所有权和恢复副本 |

`.gitignore` 不会解除已有文件的跟踪，也不是删除清单。`.env.example`/`.env.template` 仅放无凭据样例；新增二进制夹具若命中通用忽略规则，先明确用途并增加窄例外，不默认强制添加。

清理前核对引用、实际执行入口、未提交工作及其可恢复性；清理后验证文档链接和相关门禁。

同一段维护逻辑保留一个实现，更新调用方。历史命令可从 Git 查阅。

Git 跟踪文档记录用途、决定和稳定来源。依赖锁及发布制品校验所需的完整性数据保留在相应材料中。

清理时保留当前问题的复现入口、有效回归、构建和许可输入，以及仍需使用的工作树恢复包。

测试门禁、调试模板与经验见[调试维护手册](debugging-playbook.md)。
