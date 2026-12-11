# Runtime / Provider 设备收口（2026-09-30）

## 范围

所有者要求继续完成剩余工作，并明确授权独占 API36 模拟器、本地 SGLang、定向检查后提交、clean 正式 P5 后推送。订阅真实账号暂缓；不使用真机或其他账号。起点为 `36807507`，保留主目录已有未跟踪调试脚本。

本次主要修复验证入口与当前产品契约之间的漂移；不改变生产权限、模型预算、UNKNOWN 或压缩收益判定。当前状态与开放工作仍由 [status](../../development/status.md)、[HXA-232](../../completion-records/HXA-232.md) 和 [HXA-190](../../completion-records/HXA-190.md) 管理。

## 修复

- SGLang UI smoke 从旧模型标签迁移到统一模型管理弹窗。继续验证真实目录、连接与能力探测、未保存选择不落盘，以及保存后重开仍选中模型。
- Provider 完整旅程提供可压缩的旧历史，保留最近一轮，并等待界面解除发送状态后发起手动压缩；增加持久 checkpoint 断言。原来的短文本返回 `CONTEXT_NO_GAIN` 是正确拒绝，未放宽生产检查。
- JavaScript 进程死亡夹具允许一次独立的只读恢复核查，断言原脚本仅请求一次、原调用身份/参数/审批不变、无新工具执行、原 Goal 明确失败且重开不重复核查。`INTERRUPTED` 与后续结算归类 `NEEDS_REVIEW` 都保留未知副作用，不能被核查结果改成成功。
- PRoot / CLI 所有者死亡脚本按当前集成应用的 `:proot` / `:subscriptions` 私有进程与共享 UID 取证，不再要求旧 companion APK。PRoot 夹具自行安装随包 RootFS，不依赖测试类执行顺序。
- CLI 本地结果场景只禁用 Runtime 服务组件，并恢复原组件状态；不禁用整个宿主应用。增加组件状态解析的三项主机回归，涵盖默认、显式启停、相邻区块与其他 Android user。
故障执行入口：`scripts/debug/2026-09-30/run-closeout-owner-matrix.py`。默认七组；`HELIX_OWNER_CASES` 只选择指定子集并保存逐组退出码，子集不算全量。每组保留准备、SIGKILL、恢复、再次重开与安装包哈希。

## 首次推送被拒绝

正式基线记录形成 `63570f2a` 后，授权的 `git push origin main` 被 GitHub `GH013 / PUSH PROTECTION` 拒绝，定位到先前 `36807507` 的 `AntigravityOAuth.kt` 中 Google OAuth 客户端 ID 与桌面客户端参数。此前接入记录将其归为公开 installed-app identity，而非用户凭据；这不代表 GitHub 已允许发布。未申请例外、未编码隐藏参数、未重写先前提交。拒绝后的远端 main 仍为 `b51687e0`，本地验证与提交不等于推送成功。已向所有者请求明确选择配置迁移/历史清理或公开参数例外，后续结果须另行记录。
后续所有者授权移除内置 OAuth 参数并清理未推送历史。该拦截已由[输入/OAuth 收口](composer-oauth-closeout-2026-09-30.md)处理，`8e826c35` 正常推送成功；这里的首次拒绝及原始 P5 身份保留历史含义，不表示当前仍被阻塞。

故障注入时分别选择 JS 线程已有 CPU 活动、PRoot 已写启动标记，以及 CLI 执行、fetch、本地持久化和 ACK 的切点。恢复按原 job/execution/input 身份核对无重放、原结果可读及确认幂等。ACK 后可禁用 Runtime，再检查已验证本地结果的读取。
