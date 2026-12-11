# Mobile Use 默认高权限语义观察与抖音自主安装复验

Date: 2026-10-05
Related HXA: HXA-244
Affected modules: app, tools/automation

## 范围与实现

所有者要求默认使用可用高权限后端，并卸载抖音，让 Helix 自主安装。沿用[权限 ADR](../../adr/permissions/001-session-authorization.md)的原会话授权、封闭协议、物理资源租约及 UNKNOWN 不重放边界。

此前独立高权限路径覆盖截图、手势和精确条件点击，默认 snapshot/find 和节点动作仍固定普通无障碍。现在语义观察选择支持该能力且 READY 的 Root → Shizuku → Accessibility；节点动作绑定观察时的后端、窗口、树版本和原会话授权，不在失败后跨后端重放。宿主签发临时不透明节点标识，远程执行复用现有语义引擎和敏感字段遮蔽。

同时修复每次 RPC 重建私有服务/UiAutomation 连接造成的绑定超时和窗口身份变化。连接可复用，授权仍逐次复核。默认快照省略无标签且不可操作的空布局容器，完整树仍用于查找和校验；视觉手势说明普通短按为 80–120 ms，500 ms 以上为有意长按，不擅自修改提交参数。应用启动及全局返回/主页仍保留普通无障碍实现，本次没有声称迁移这些操作。

```bash
./gradlew :tools:automation:testDebugUnitTest :extensions:mobile-use:testDebugUnitTest \
  :app:testDeveloperDebugUnitTest :app:assembleDeveloperDebug :app:assembleDeveloperDebugAndroidTest \
  :app:assembleConsumerDebug :app:assembleConsumerDebugAndroidTest \
  :app:lintDeveloperDebug :app:lintConsumerDebug spotlessCheck detekt
python3 -m unittest scripts.tests.test_mobile_use_contract
python3 scripts/verify-integrated-runtime-apks.py
bash scripts/check-docs.sh
git diff --check
```
