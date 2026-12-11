# Helix 自主操作安装抖音与酷安

Date: 2026-10-05
Related HXA: HXA-244
Affected modules: app, tools/automation

## 授权与设备

所有者明确要求安装最新版到模拟器，使用 Helix 安装抖音，遇到问题修复并继续，成功后再让 Helix 安装酷安。这次授权包含真实模型持续测试。使用 emulator-5554，API36 ARM64，Developer，当前配置 Qwen3.8-27B；没有使用真实设备或登录应用账号。

## 本轮修复

- 活跃 Mobile Use 默认提供 ui.launch；用它替换默认集合中已有替代方式的 ui.ime_enter，保持工具预算和可搜索能力，不增加权限。
- 显式 Root/Shizuku 精确点击缺少字段时，在副作用前返回明确参数错误；不再只报 Required value was null。
- Linux 工具说明明确 PRoot 不是 Android ADB/root shell，路径取决于运行时挂载，Android 应用/存储界面应使用 Mobile Use。
- 酷安动态网页暴露全树版本对节点动作过于严格的问题。宿主保存并传递目标节点指纹；远端核对目标语义、位置及窗口，再执行现有 fresh-root 校验。无关页面变化可接受，目标改变仍拒绝。截图的目标变化改为明确 TARGET_CHANGED；坐标手势校验不放宽。

夹具按系统设置实际页面选择标签，等待有界只读观察就绪，每次调用使用独立身份。无关树版本变化可接受、目标文字/状态/位置/窗口变化拒绝、缺失指纹拒绝由主机回归覆盖。
