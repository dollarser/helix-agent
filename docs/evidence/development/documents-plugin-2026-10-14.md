# 统一文档插件：主机交付（2026-10-14）

范围：[HXA-284](../../completion-records/HXA-284.md)、[ADR-WORKSPACE-006](../../adr/workspace/006-pdf-reading.md)。Owner授权按统一PDF/DOCX方案实施，可继续调研；本轮设备/真实模型not requested。起点dd36b673；本记录只证明下列主机范围。

## 实现

- 一个documents原生插件，inspect/read/view、完整发现操作组、document-reading按需Skill。PDF/DOCX预览不冒充全文，附件未选插件提供选择入口，不自动启用。
- Room会话索引与既有ContentStore二进制publication/GC共用不可变内容，逐调用按原来源重验会话和权限。源变化显式inspect，外来/丢失内容失败，不回退同名文件；永久删除保护其他会话仍引用内容。
- 一次性isolated UID文档服务，只传源只读FD/图像输出FD及结构参数；实际死亡后才释放容量。PDF平台文本/页面/直接区域渲染，DOCX有界ZIP/SAX主体段落/标题样式、表格行/列及图像关系。
- 拒绝DTD/实体、根命名空间伪装、关系/成员穿越、重复成员、解压/成员/XML/图像超限，外链不获取、宏/OLE不执行，复杂对象/未覆盖范围明确partial。
- 文档图像走既有归一化、会话/Turn绑定与最终发送检查；imagePrepared不等于像素已发送。INTERNAL_OBSERVATION仍保留引用但不进入普通成果列表。来源面板打开当前原文件并提示变化，位置以页/块及hash标注，不承诺精确跳转。
- 删除旧files.read_pdf工具/port，原测试覆盖迁入新插件、快照仓库与实际隔离夹具；没有兼容别名、外部引擎/新依赖或账号操作。

## 参考与取舍

参考[Claude插件组织](https://code.claude.com/docs/en/plugins)的组件同包/Skill按需加载；采用[Android PdfRenderer](https://developer.android.com/reference/android/graphics/pdf/PdfRenderer)及[WordprocessingML结构](https://learn.microsoft.com/en-us/office/open-xml/word/structure-of-a-wordprocessingml-document)。保留Android授权和持久状态边界，不搬入桌面Python/LibreOffice，不复制参考源码。平台PDF适配和可终止Binder生命周期由App文档工作进程承接，DOCX包/结构读取位于extensions:documents，经同一DocumentParser端口调用。

新增开发库Room v1基线会使旧开发库不兼容；当时的后续安装安排要求先确认风险并备份，本轮未安装或操作现有数据库。后续操作权限及开发测试数据策略以根 `AGENTS.md` 和当前用户请求为准，不由本页历史安排追加限制。来源预览打开当前原文件，旧hash不保证对应当前原文；过期引用应重新inspect。仍被会话引用的内部内容不作无引用LRU清除。
