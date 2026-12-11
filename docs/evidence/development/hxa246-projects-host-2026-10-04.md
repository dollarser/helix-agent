# HXA-246 本机项目主机交付记录

项目按新的资源身份组织开发数据。设计见 [ADR-WORKSPACE-005](../../adr/workspace/005-projects.md)，使用见[项目功能](../../product/projects.md)。

## 交付范围

- Room v1 baseline 新增 projects/project_sessions；资源行移除歧义 projectId；项目主目录加入清理引用保护。项目聚合使用修订号和事务内审计。
- 项目列表、搜索、归档/恢复、编辑/删除；详情会话/文件/任务/成果；会话设置提供归属及回到项目入口。
- 新会话共享主目录与当前明确模型选择，权限来自新会话默认值；已有会话加入/移出只改归属，不移动文件。分支从未归档来源项目继承归属。
- 活动 Turn、排队输入、未完成 Goal、非终态工具调用阻止成员转移/删除。项目指令走现有 PromptRegistry；项目记忆按显式身份解析，工具进一步匹配持久 session/turn/toolCallId 和运行状态，旧调用不能重定向。
- 项目历史读取成员会话的完整记录，空集合保持为空；未归属计划不展示。文件管理器“工作目录”统一容纳项目和会话，独立首页不变。
- 不新增旧库迁移或兼容接口。旧开发数据库可能重建，数据库外文件保留。项目删除保留会话、目录、文件和已有记忆；重建同名项目不会继承旧记忆身份。

## 验证与修复

旧夹具存在以下问题：旧 Workspace 测试引用已移除字段、数据库表数仍写死 50、Room 不是 AutoCloseable 的测试写法和新增代码格式/聚合阈值问题。对应修复为新资源身份断言、当前 52 表基线、finally 显式关闭测试数据库和局部格式/职责说明；没有删除场景、放宽失败结果或跳过测试。

```sh
./gradlew :core:storage:testDebugUnitTest \
  :app:testDeveloperDebugUnitTest \
  --tests '*MemoryServiceTest' --tests '*MemoryToolsTest' \
  --tests '*ShellRepositoryTest' --tests '*SettingsNavigationTest' \
  --tests '*TasksDashboardProjectionTest' \
  :app:assembleDeveloperDebug :app:assembleConsumerDebug \
  :app:compileDeveloperDebugAndroidTestKotlin \
  :app:compileConsumerDebugAndroidTestKotlin \
  :core:storage:compileDebugAndroidTestKotlin spotlessCheck detekt --console=plain
bash scripts/check-docs.sh
git diff --check
```

`ProjectPersistenceDeviceTest` 覆盖新库重开、删除保留、活动调用核验、未完成调用阻止移动与事务回滚；`ProjectServiceDeviceTest` 覆盖目录共享、成员变化及全局最近窗口之外的项目历史。

完整项目历史目前按成员读取，极大历史量的分页体验仍可后续优化。云同步、协作、Git 自动快照/回退不属于本次交付，已有 Git 入口仍不等于恢复能力。
