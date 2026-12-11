# Mobile Use 安装与授权交互优化（2026-10-06）

## 实施

- 高权限语义观察与动作共用系统安装器公开按钮例外：PackageManager 解析系统 APK 处理器，校验组件、资源 ID、Button 类型和非密码/不可编辑属性；仅在全手机且无排除应用授权下生效。未知敏感节点、密码和保护窗口未放开。
- `ui.apps` 升至工具版本 2，可传目标 `packageName`，返回 INSTALLED、NOT_INSTALLED、UNKNOWN；受原调用范围与发布前授权复查约束。普通列表缺失不再作为卸载证明。完整包可见性不足时不能声称目标不存在。
- 内置 Skill 区分安装来源、安装器与目标应用；补充无进展、安装器无障碍限制、实际调用截图而非计划式结束的指导。STALE_TOKEN/TARGET_CHANGED 反馈提示刷新观察；重复失效时可选择现有 `ui.click_match` 原子匹配，不放宽窗口或 token 校验。
- 集中授权页优先展示设备控制，普通悬浮窗归入此组；Standard 没有相关能力时不留下空分组。Root 显式授权后连接已启用功能注册的服务，关闭插件不连接；打开页面及被动状态观察不申请、不连接。
- 评测夹具增加跨 UID 的测试 APK 安装文件存在检查，防止未准备页面就消耗模型额度；临时模型迁移测试代码已删除，Root 测试凭据已清理。

每项单次用户任务，不追加“继续”指令、不代点确认；独立查询系统包状态和持久化 turn 终态判定。

### 原因与后续修复边界

Android 16 的 [View.onFilterTouchEventForSecurity](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/core/java/android/view/View.java) 在相应平台开关启用时，拒绝非 accessibility-tool 服务向敏感 View 注入触摸；这与遮挡过滤是独立分支。官方[安全说明](https://developer.android.com/blog/posts/enhancing-android-security-stop-malware-from-snooping-on-your-app-data)说明了敏感视图对读取和交互的限制。当前 Helix 未声明 `isAccessibilityTool`，与其通用 Agent 定位一致，不应为操作安装器冒充残障辅助工具。

- 截图可以补充模型对按钮位置的认识，不能改变 Android 对触摸来源的判断；盲目多次截图和手势无法解决此限制。
- 手势完成回调只证明注入序列完成。当前工具已有“验证实际结果”提示，必须保持派发结果与业务结果的区别。
- 已授权且就绪的 Root/Shizuku 是不同输入来源；普通无障碍遇到这种页面需要用户完成确认。不能将 API36 结果推广为所有 Android/OEM 安装器必然失败。
- 另有独立的工具描述问题待修复：`ui.device.screenBounds` 表达目标窗口矩形，而 `ui.screenshot.screenBounds` 表达截图映射区域。弹窗时两者不同，模型若用窗口原点修正全屏坐标会点错。应明确区分 `windowBounds` 和截图坐标映射，增加非零窗口原点测试。
- 截图描述当前偏向“语义失败则立即使用手势”，缺少系统敏感交互例外。应在描述和反馈中明确截图不是绕过系统触摸过滤的手段；仍由模型决定任务策略，不增加安装任务专用流程。

## 定点审查后的工具反馈优化

所有者随后要求落实优化。本轮统一 `ui.device` 全屏与窗口坐标，工具版本升为 4；截图仍携带自身的映射区域。补充非零窗口原点、裁剪截图映射和原始绝对坐标传递的主机回归。工具与内置技能明确节点缺失原因未知、视觉兜底仍有效、系统可能过滤触摸，以及派发不等于生效；不增加自动跨后端重放或任务专用决策流程。

定点设备夹具增加 `no-semantics` 按钮模式，断言语义观察没有按钮文字且固定坐标触摸可以生效；敏感按钮拒绝的原用例保留。本轮设备验证 not requested，仅编译设备用例，没有使用模拟器、调用模型或安装 APK。

无语义夹具在自定义 View 的 Canvas 上绘制标签，分别断言语义观察不能读到文字、坐标触摸增加计数。
