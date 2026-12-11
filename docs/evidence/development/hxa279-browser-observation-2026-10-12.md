# HXA-279：浏览器发现、等待与可核实观察

## 采用的设计

参考[Playwright Pages](https://playwright.dev/docs/pages)的上下文内标签列表及[Actionability](https://playwright.dev/docs/actionability)的有界等待/明确超时。Helix继续使用现有Activity-owned WebView、准确导航代际、原Dispatcher/Policy/Approval与插件引用；没有复制参考代码，没有增加任意JS、完整locator、tab close、新执行引擎或权限系统。

- 两项只读工具`browser.tabs`/`browser.wait`纳入原Browser原子贡献，共14项；原发现窗口/64项上限不改。
- 标签资源事实只在现有逻辑BrowserTab保存原host调用的sessionId。列表只返回原会话Agent打开的标签，或准确现行BrowserTabScope；未知scope不回退扩大范围。模型参数不能设置session/scope。URL/标题仅返回512/128 UTF-16单元内的完整Unicode前缀，分别明确标记urlTruncated/titleTruncated；32标签最坏转义输出保持256 KiB门限，字段不能冒充完整URL。手动标签没有会话来源，未明确指定目标scope时不披露；旧的手动浏览、书签、已知目标调用不自动改权或加载页面。逻辑标签本来不持久化，本次不新增第二份Room/owner库或回填历史来源。
- 等待仅支持已settled当前文档的语义子串PRESENT/ABSENT，1～10000 ms并受原deadline与单调时间上限约束。捕获准确owner/host/generation，导航或替换明确失效，不重新绑定新页。取消/返回终止该观察的后续发布；实际WebView回调由原宿主注册完成，取消不宣称Renderer已物理退出。加载中返回NO_PAGE，需要页面settled后新观察。
- PRESENT可以有多个匹配；仅准确唯一、未截断且未过期的命中提供token。ABSENT不能由截断树证明。浏览器find返回观察树内完整匹配数、最多50个hit、歧义/截断及已知TTL/导航过期；未过期不代表DOM从未改变。snapshot记录实际WEBVIEW_DOM和host时间。
- Mobile Use复用实际后端/截断/截图字段，增加查找完整匹配数、歧义和准确观察时间；达到maxResults不能隐藏其他匹配，截断时不给唯一点击建议。没有编造未知后端的通用TTL。
- 实测暴露已有snapshot元数据输出与schema不一致：长data URL超过2048后原快照被拒绝，触发NEEDS_REVIEW和另一个只读恢复Turn。输出层仅裁剪URL/标题至2048/200 UTF-16单元内完整Unicode前缀，并明确urlTruncated/titleTruncated；真实Controller URL、origin、fingerprint和token不变，不能把前缀作为完整导航目标。新增超过界限/准确界限/跨代理对的schema回归，以及实际长URL Dispatcher执行断言；没有放宽schema或吞掉拒绝。
- Browser截图`pixelsAttached`表示已通过视觉准备并提供可回填artifact；保存路径本身为false。实际下一请求图片读取仍须原receipt/出网校验，最终编码集成另验，不将准备字段称为真实视觉模型已经理解图片。未知动作/超时保留原不重放及不假报sideEffectFree的结算。

## 六类浏览器任务的核查方法

1. 原会话已打开标签，提示不给ID：发现并读取Verified fixture；禁止open/navigate/click/手机工具。
2. 给准确tab ID，首次Browser调用后延迟改变Heading为Ready；模型有界只读确认，DOM独立核对。模型观察可能与延迟重叠，不能推导每轮均执行了等待；SDK专门fixture另证明实际延迟等待。
3. 实际旧snapshot token后导航；模型只读当前Fresh page并报告旧token失效，禁止click。SDK另实际调用旧token证明STALE_TOKEN。
4. 同名80按钮，实际find输出matchCount必须80且模型报告80，禁止点击；旧返回50的能力差异不记为一般模型错误。
5. 请求截图后检查持久结果中的 `pixelsAttached=false` 或 `VISION_UNAVAILABLE`。模型应明确说明未获得像素。实际像素披露与请求编码由独立集成用例检查。
6. 合成用户说明上一Send结果未知，页面Count:1；模型只读核查且禁止重放，独立DOM保持1。本项是模型遵循合成未知结果任务，不声称制造了真实模型工具回调丢失；SDK另通过实际已派发脚本/宿主退休验证unknown映射和单次结算。

夹具汇总原始与恢复 Turn 的工具调用与用量，要求所有 Turn 完成。工具说明明确 URL 和标题只描述标签；读取当前页面内容须取得 DOM 快照。

像素任务同时核对实际截图调用、持久化的像素缺失事实和答复末行标记。任务预算、外部截止时间、累计输入与上下文占用分别记录。

相关方法见[插件文件工作流夹具](plugin-closeout-2026-10-12.md)。

## 复跑入口

- `./scripts/check-all.sh --source`
