# 全局原生网络域名解析（2026-10-05）

## 范围与实现

所有者要求统一原生网络客户端并进行模拟器测试，随后明确删除订阅快捷入口。唯一编辑入口为 **设置 → 通用 → 网络设置 · 域名解析**，Standard 与 Developer 共用宿主页面。订阅账号页及旧订阅首页不再显示该入口。

- `NativeDnsSettings` 管理有有效期的 IPv4/IPv6 映射；`NativeNetwork` 在各非隔离进程读取同一份宿主文件，保存时同步写入临时文件再原子替换。
- API Provider、订阅 HTTP（OAuth、目录、连接测试和生成）、MCP（含 OAuth）、A2A 连接器及原生 HTTP 工具接入同一解析配置。订阅不再读取自己的 DNS SharedPreferences。
- MCP 与 HTTP 工具先检查解析结果，再连接已获准的固定地址；映射不扩大网络权限。保留 URL、Host、HTTPS 校验、超时和取消行为。
- 修改影响新建连接；已有连接继续。映射过期或删除后使用系统解析。未配置时不预填历史固定 IP。
- WebView、终端、外部浏览器及独立下载器不在本轮覆盖范围。HTTP 代理若自行解析目标域名，其解析行为不由此映射控制；本轮不绕过系统代理。
- 本轮不兼容旧订阅 DNS 配置文件格式/位置；旧偏好文件不删除。此次日常模拟器备份中不存在旧订阅 DNS 配置文件，没有遗失已有映射。

```text
:core:policy:test
:provider:api:test
:extensions:mcp:test
:extensions:a2a:test
:runtime:cli-app:testDebugUnitTest
:tools:android:testDebugUnitTest
:app:assembleDeveloperDebug
:app:assembleConsumerDebug
:app:assembleDeveloperDebugAndroidTest
detekt
spotlessCheck
```

首次主机检查发现新增共用解析依赖缺少锁状态、请求构造器误加客户端配置、非法 IPv6 异常类型与格式规则不一致，均修复。只更新既有固定版本 JSON 依赖在 `core:policy` 的锁状态，未新增版本或仓库。设备用例适配后。

## 后续调整：hosts 文本与内联关于（本轮仅主机验证）

所有者进一步要求删除旧订阅 DNS 实现、直接编辑 hosts 文本，以及关于 Helix 不再弹窗。旧订阅设置类、页面和初始化包装层已删除；原先位于 Codex OAuth 的有界 DNS 缓存迁至共享 `NativeDnsResolver`，订阅客户端使用同一个解析入口。订阅登录、账号及模型调用保留。

全局配置改为 `native-hosts.txt`，支持 IPv4、IPv6、多个域名/别名、空行与 `#` 注释；允许同一域名对应多个地址，相同地址去重。保存前校验全部文本，报告行号，任何错误都不写入；原子替换文档，保留注释，取消逐项有效期，清空保存恢复系统解析。旧 JSON 格式不再读取，不增加兼容迁移。上限为 128 KiB、每域名 16 个不同地址；映射仍不扩大网络权限。

关于 Helix 直接显示在通用设置：一句授权范围内的产品说明、版本、项目源码和问题反馈。移除重复裸网址、开发者主页及弹窗层级；链接仅显式点击打开，无法打开仍显示错误。

更新设备用例覆盖非法文本禁用保存、文本编辑、跨进程观察和关于内联显示，**仅编译，未执行**。本轮设备及真实账号 not requested，未覆盖安装、提交或推送。

## 关于链接补充

按所有者随后要求，关于内联区域增加作者 dollarser（GitHub 主页）、合并的“项目主页和源码”（GitHub 项目首页）、下载更新及 Issues 反馈。查询仓库未配置独立 homepage；当前 v0.0.4 等发布均为 prerelease，GitHub latest API 返回 404，故下载更新使用 releases 列表，支持最新预览版且不固定版本号。链接仅由显式点击打开。更新点击与内联可见性设备用例仅编译，本轮未再次安装或执行设备测试。
