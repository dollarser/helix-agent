# HXA-244：Conversation 持久 Mobile Use 授权与应用选择验收

## 交付结论

用户/系统应用选择器、Conversation 级持久授权、运行态重建和原生截图共享已经接入。此前 HXA-243 的临时许可和切换接收方确认初稿由本轮契约替代，工具执行和图片来源校验仍走既有管线。

### 应用选择与会话配置

- `AutomationApplicationPicker` 提供全部、用户应用、系统应用、已选四类筛选，支持名称/包名搜索、多选、刷新、滚条和取消保留。包名用于显示身份，不再是主要输入方式。
- `AutomationApplicationCatalog` 使用实际安装应用信息分类；无 launcher、已禁用或当前不可见的已选应用有明确状态。刷新和搜索不丢失原有选择。仅 Advanced 声明应用列表查询权限，Standard 不引入该权限或 Mobile Use 服务。
- 选择器确认只更新表单；“保存并开启”才写入当前 Conversation。系统能力未就绪或尚未选择模型时也可以先保存，不假装已经具备执行条件。
- `MobileUseGrantStore` 使用同步设置存储，按 Conversation ID 保存完整应用集合、范围身份和屏幕共享配置。无 TTL 或动作数配额。长集合使用规范化全值摘要作为有界审计引用，完整集合仍用于真实授权；1,000 个包名的保存/重建有主机回归。

### 授权持久，运行态可重建

授权不依赖锁屏、进程、服务或当前模型的暂时状态。熄屏/锁屏、服务断开或系统权限丢失、进程/设备重启只使操作暂时不可执行，不删除 Conversation 配置。条件恢复后，下一次获准工具调用可重新建立运行态；不自动重放中断动作，不恢复旧节点/frame。

`ChatDispatchRequests` 使用原调用的 Conversation 取得 Scope，Dispatcher 将批准的 `authorizationScopeRef` 传给 executor。执行前再次核对保存范围；B 会话不能借用 A 会话授权。范围修改生成新 grant 身份；不变的保存复用原身份，不额外制造确认。

用户关闭会话中的 Mobile Use 或点击绑定该授权的通知停止按钮时，才撤销持久配置。旧通知不能误关后来运行的其他 Conversation 或新范围。保存/关闭失败明确报错，当前进程停止使用未确认配置；不能把写入失败说成已经持久撤销。

### 原生截图不逐图确认

保存 Mobile Use 时，界面说明截图可供本会话当前及以后用户选择的模型处理，并显示接收 Provider、模型和网络 origin。后续原生截图、换 Turn 或用户切换模型不再创建 Mobile Use 图片确认卡；这不等于绕过会话的工具权限。

`WorkspaceToolImagePublisher` 和 `MobileUseScreenConsent` 持久登记采集 Scope、Conversation、Turn、哈希和媒体类型。每次请求自动建立与实际图片/接收方一致的校验凭据，最终读取字节时由 `BoundImageAccess` 再检查归属、活动 Turn、视觉能力、哈希和接收方。凭据重建不是新的用户审批；旧范围不能给旧截图重新贴新授权。

真实 OnDeviceLocal 模型不走远端图片确认，仍验证图片来源和 Mobile Use 会话配置。没有视觉能力时保留图片产物并说明没有回填像素；普通附件、浏览器截图或文件读图不会借用 Mobile Use 的原生截图共享规则。图片文件保留/删除沿用现有会话产物机制，已外发数据不声称可以撤回。

会话工具模式保持原义：FULL_ACCESS 不额外增加 Mobile Use 逐动作确认，APPROVAL_REQUIRED/READ_ONLY/CUSTOM 和工具禁用仍按用户设置执行。Android 自身权限、受保护窗口及真实物理资源边界不变。
