# 插件选择、任务停止与系统授权架构精简

## 实现

- 会话启用只保存在 Room 通用插件选择中，增加选择身份；重复启用保持身份，关闭再开启生成新身份，默认选择也生成身份。删除 core/policy 的 Mobile Use 配置存储；插件只保存全局配置，执行范围从会话选择与配置版本推导。避免两个存储分别成功/失败造成开关与执行范围不一致。
- 通知停止通过 PluginTaskHost 停止绑定的任务，不更改会话插件开关。运行身份包含 Turn 区分；旧通知不影响同会话的新任务。原始执行、取消、结果未知和审计规则保持。
- Helix 的 Root 授权请求不再顺带绑定 Root 服务。Mobile Use 和 Root 诊断通过 DeviceAccess 复用已授权的 shell 建立各自连接；缺少现存授权通道则拒绝连接，不从插件连接入口启动授权请求。不同 consumer 的断连仍隔离。
- HelixPlugin 统一贡献内置指导、优先工具、数据来源、派发及图片范围和配置校验。聊天请求、工具排序及派发通过通用注册表解析，移除 Mobile Use 专用提示词与派发接线；仅选中且已发布、契约匹配的插件可贡献上下文。管理页只读查看仍可用。

系统授权仍位于“设置 → 权限与安全 → 授权管理”；插件全局范围和连接位于“扩展 → Mobile Use → 插件设置”；会话只选择是否使用插件。系统授权不是第二次模型授权，也不会自动选择所有插件。

```sh
./gradlew :extensions:plugin:test :extensions:mobile-use:testDebugUnitTest :core:policy:test :core:storage:testDebugUnitTest :tools:root:testDebugUnitTest :app:testDeveloperDebugUnitTest :app:assembleDeveloperDebug :app:assembleDeveloperDebugAndroidTest :app:assembleConsumerDebug :app:assembleConsumerDebugAndroidTest :extensions:mobile-use:assembleDebugAndroidTest :app:lintDeveloperDebug :app:lintConsumerDebug detekt spotlessCheck --offline --console=plain
python3 -m unittest scripts.tests.test_mobile_use_contract
python3 scripts/verify-integrated-runtime-apks.py
bash scripts/verify-variant-boundaries.sh
bash scripts/check-docs.sh
git diff --check
```
