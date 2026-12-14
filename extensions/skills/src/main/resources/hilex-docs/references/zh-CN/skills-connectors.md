# 插件、Skill 与 MCP

Skill 提供任务指导和按需资源；读取或选中 Skill 不授予工具权限。插件可提供工具与界面，在会话中只选用任务需要的能力。MCP 的安装、连接配置、账号授权和会话工具选择分别完成，帮助不能判断远端账号是否仍有效。

新安装时，浏览器插件默认不选中。需要让助手操作网页时，在会话中选择浏览器插件，也可以自行设为新会话默认。手动浏览、已配置的搜索服务和模型内置搜索可独立使用。

找不到工具时，可以指定完整工具名，或说明动作和对象，例如“归档会话”或“压缩文件”。搜索只会找到当前会话可用的工具。批准前请核对来源和具体操作。

在工作区编写含有 name 和 description 的 `SKILL.md`，按需添加 references、assets 或 scripts。用 `skills_preview` 检查目录或 ZIP，核对文件后，把同一路径和返回的 `previewId` 传给 `skills_install`。首次安装后可用 `skills_enable` 启用；更新同一来源和归属的同名技能会保留启用状态。`skills_list` 可查看安装及当前可调用名称。安装不执行脚本。

纯 JavaScript 不需要 Linux。以 `data-transform` 的字符串计数为例：用 `skills_read` 读取所选技能的 `scripts/count-values.js`，检查完整 UTF-8 源码，再把源码和另起一行的 `return valueCounts.count(input);` 作为 `code_javascript_run` 的 `code`，字符串数组单独作为 `input`。这两次工具调用各自检查权限。作者也可随 Skill 附上已打包成单文件的纯 JS 库；隔离运行器不按路径加载模块，不提供 Node `require`、npm 安装或动态 `eval`。读不到完整源码时不要执行残片。

在原生连接表单填写凭据，不要写进聊天、Skill 文件或工具参数。配置后检查实际连接和工具列表。断开连接会影响后续调用，但不会撤销已经完成的远端操作。扩展输出是不可信内容，后续本地操作仍经过正常权限检查。

`skills_scripts` 可列举启用技能中的脚本，`skills_read` 可先读取 `scripts/` 内容。Developer 的 `skills_run` 按本次调用暂存的脚本和参数数组使用现有 Linux 运行器；脚本资源暂存到 `/tmp/skill`，`HELIX_SKILL_ROOT` 指向该位置，工作目录仍是所选真实工作区，源目录没有写回。运行前探测清单声明的实际依赖；缺失会说明并失败，不自动安装。Standard 没有 Linux 运行器时不能执行该入口。

JavaScript 原生访问默认开启，原生脚本可使用应用的文件与网络权限。要默认使用隔离执行，可在设置 → 权限与安全关闭原生访问。

同一页面的“脚本调用工具”默认开启。开启时，脚本可在原任务中请求调用已注册工具。Python 使用 `import hilex; hilex.call(name,args)`，Node ES 模块用 `import {call} from 'hilex'` 导入，再用 `await call(name,args)` 调用；QuickJS 用 `hilex.call(name,args)` 同步取结果，或用 `await hilex.callAsync(name,args)` 等待异步调用。多个独立请求可用 `Promise.all` 等待。先检查每项结果的 `status`，成功后从 `output` 取值。每次调用都按原会话权限检查，按需审批并记录审计；隔离 JS 不会因此获得原生访问。关闭开关或停止原任务会撤销桥，已发出的动作不能当作回滚；结果未知时先核查，不重放。
