# 抖音安装诊断与统一扩展交互

Date: 2026-10-04
Related HXA: HXA-244, HXA-129
Affected modules: app, tools/files, tools/automation

## 范围与事实

所有者要求修复安装抖音失败、在模拟器验证，并统一扩展安装和会话启用交互；明确允许一次使用当前模型的真实任务。工作树已有大量未提交工作，本记录只覆盖以下增量。

原失败记录包含三条不同边界：旧 APK 的 `ui.apps` 被 ACCESSIBILITY_AUTOMATION 能力门槛拒绝；随后模型转向 Linux；写入不存在的 `work/` 父目录触发 IllegalArgumentException，使调用进入未知结果核查。核查另有 FGS_SERVICE_LOST。不能从最终通用提示推断账户额度不足。

## 修复

- 写文件发布前检查父目录，缺失时给出 `files.mkdir` 或已有目录的可操作提示，不把尚未开始的发布误记为未知副作用。
- Mobile Use 默认工具曝光以部分可用的应用查询判断，并保留 `ui.apps` 与 `ui.find`；原有工具数量上限不扩大。
- 前台服务正常停止与新请求交错时重新建立通知，异常销毁仍中断任务；重新启动被拒绝也保持明确失败。此为源码确认的竞态修复，不声称已证明原设备每次中断均由此造成。
- 恢复失败文案不再无证据归因于模型、授权或额度。
- 语义观察不可用时明确提示独立检查 `ui.device`、截图和可用手势；授权拒绝、敏感界面不获得绕过提示。模型决定流程，不新增安装专用状态机。

## 统一扩展交互

沿用安装目录、组件所有权、会话选择和权限四个既有边界，见 [连接器 ADR](../../adr/connectors/003-ownership-and-installation.md)。

- 扩展首页默认“已添加”，另有“发现”；导入插件、MCP 配置和技能收进“添加扩展”，已安装项可搜索。
- 插件为管理单位，独立安装的技能单独显示，插件拥有的技能不重复展示。
- 安装后可进入“本次可用能力”，统一选择插件与独立技能；会话输入入口不再单列技能选择。
- 卡片提供配置状态、使用和管理；组件工具列表默认折叠。配置完成不等于获得执行权限。
- Mobile Use 保留内置插件的系统能力设置入口，实际操作仍逐次经过授权与执行管线。

含私人会话数据的数据库不归档到仓库。

```bash
./gradlew :tools:automation:testDebugUnitTest :app:testDeveloperDebugUnitTest \
  :tools:files:test :extensions:plugin:test \
  :app:assembleDeveloperDebug :app:assembleDeveloperDebugAndroidTest \
  :app:assembleConsumerDebug :app:assembleConsumerDebugAndroidTest \
  :app:lintDeveloperDebug :app:lintConsumerDebug spotlessCheck detekt --console=plain
python3 -m unittest scripts.tests.test_mobile_use_contract
python3 scripts/verify-integrated-runtime-apks.py
```
