# Mobile Use 五项优化：授权共享与插件自治

## 基线与范围

基线提交 `73be3752` 保存此前累计代码、文档与测试，不包含临时调试脚本。本轮后续变更尚未提交。

| 项目 | 实现 |
| --- | --- |
| 收拢自动化实现 | 引擎、Root/Shizuku 自动化适配器、工具与测试归 extensions/mobile-use；删除 tools/automation 模块 |
| 宿主与插件边界 | tools/device-access 管理系统权限和隔离连接；停用插件不撤销 Helix 系统授权；原 Dispatcher/图片/任务停止接口不变 |
| 统一能力选择 | 后端声明操作集合；选择器按实际操作、授权/连接状态选择；不支持的 Root 不遮蔽支持该操作的 Shizuku |
| 工具与上下文 | 移除 backend 输入；动作输出 observationRequired 与 nextObservation，内置 skill 明确全部旧 token 失效 |

## 收敛结果

实现边界为：Helix 管无障碍/Shizuku/Root 的系统授权入口与状态、使用方连接；Mobile Use 管自动化引擎、特权自动化协议、观察/动作工具、内置 skill、停止与接管交互。系统已授权不等于插件已启用或某个会话已授权。Root 断开只释放该使用方连接，不再关闭进程共享的 libsu Shell。旧 `tools/automation` 模块、工具级 backend 参数及旧的整组能力判断已删除，没有兼容桥。

```sh
./gradlew :extensions:mobile-use:testDebugUnitTest :tools:root:testDebugUnitTest :core:policy:test :extensions:plugin:test :app:testDeveloperDebugUnitTest :app:assembleDeveloperDebug :app:assembleDeveloperDebugAndroidTest :app:assembleConsumerDebug :app:assembleConsumerDebugAndroidTest :extensions:mobile-use:assembleDebugAndroidTest :app:lintDeveloperDebug :app:lintConsumerDebug detekt spotlessCheck --offline --console=plain
python3 -m unittest scripts.tests.test_mobile_use_contract scripts.tests.test_emulator_input
python3 scripts/verify-integrated-runtime-apks.py
bash scripts/verify-variant-boundaries.sh
bash scripts/check-docs.sh
git diff --check
```

模块迁移使用现有依赖图中的 annotation 1.7.0 并更新锁文件。
