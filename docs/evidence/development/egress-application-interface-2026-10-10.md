# 外发规则权限页应用接口验证（2026-10-10）

HXA-255，起点 `9c5ee3ab`。所有者要求继续完成架构审查，并延续原任务逐项提交/模拟器验证范围。仅应用接口、UI归属和回归，未调整实际授权范围、渠道、TTL或持久存储schema；未操作真实手机或调用模型。

## 改动与依据

EgressRuleService 在 IO 校验 Provider/MCP 精确ID、规范端点、APP scope和既有固定TTL，再调用原仓储；展示仅输出 ID/目标/源/category/scope/到期时间。MainActivity/Settings不再传递规则仓储，页面移到 `permissions/ui`。PolicyEngine仍读取原Room仓储，页面模型不构成授权来源。

取消与致命错误传播，普通错误返回失败；异常没有message时仍明确显示错误，可重试读取。写入完成后读取失败如实显示失败，不回滚已提交事实，不自动重放写入。创建期间用户的新表单内容不因旧写入完成而清空。

参考[Android分层/UDF/生命周期建议](https://developer.android.com/topic/architecture/recommendations)与[审查中的Agent参考](../../research/topics/architecture-and-test-maintenance-audit-2026-10-10.md)，复用现有手工容器、Result、协程和Policy值类型，不新建权限注册表/框架、未复制参考代码。沿用ADR-PERMISSIONS-003应用服务规则。

稳定入口 `scripts/run-owned-emulator.py --avd Helix_Main_Verify_API36 --port <空闲且当轮授权端口> --apk <对应DebugApp> --test-apk <对应AndroidTest> --timeout 600 --memory-mb 4096 --output <新的build目录>`；Developer classes=`com.helix.app.ui.EgressRuleUiTest,com.helix.app.ui.EgressRuleFailureUiTest,com.helix.app.ui.PinyinComposerDeviceTest`、runner=`com.helix.agent.developer.test/com.helix.app.HelixAndroidJUnitRunner`；Consumer classes=`com.helix.app.ui.EgressRuleConsumerAbsenceTest,com.helix.app.ui.ProfileConsumerFixedTest,com.helix.app.ui.PinyinComposerDeviceTest`、runner=`com.helix.agent.test/com.helix.app.HelixAndroidJUnitRunner`。语言未配置须先在自有实例准备，不能默认为pass。
