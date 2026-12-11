# HXA-247 文件交接主机验证

日期：2026-10-04
范围：[HXA-247](../../completion-records/HXA-247.md)，独立文件发现、附件与目录交接、成果定位与交付。

## 当前实现

文件首页保留稳定位置，新增有界最近打开/收藏；位置只保存 scoped 引用，元数据持久化成功后发布。增加当前/新会话附件入口、Workspace/SAF 目录任务入口。目录先验证再建草稿；目标会话改变或调用取消后不转投另一会话。保留原文件名，复用原附件分类/导入，不自动发送。

会话成果增加文件管理器定位和交付操作，任务/成果共用原路径定位；完整文件分享与预览文本分享分开。项目页复用同一文件交接组件，目录不自动推断项目成员关系。抽屉仍按会话、项目、模型、扩展、终端、工作、设置排列。

## 验证方法

执行命令：

```bash
./gradlew :app:assembleDeveloperDebug :app:assembleConsumerDebug \
  :app:testDeveloperDebugUnitTest --tests 'com.helix.app.files.*' \
  --tests 'com.helix.app.chat.ChatDraftStoreTest' \
  --tests 'com.helix.app.chat.SessionDraftTest' \
  --tests 'com.helix.app.ui.SettingsNavigationTest' \
  :app:compileDeveloperDebugAndroidTestKotlin \
  :app:compileConsumerDebugAndroidTestKotlin spotlessCheck detekt --console=plain
bash scripts/check-docs.sh
git diff --check
```

`FileConversationHandoffDeviceTest` 覆盖当前及新会话的附件交接、中文显示名、交接后不自动发送、切换会话后拒绝陈旧目标，以及目录失败时保留原会话。

## 失败修复

- 初次记录存储测试暴露 app 模块没有启用生成序列化器。改用项目已有 JSON 基础能力显式编码版本与字段，不增加编译插件或依赖。
- 目录入口最初先建草稿再验证，失败可能替换原会话。改为结构化挂起调用，先验证、再在主线程复核原会话身份并创建，不让界面离开后的异步结果改选会话。
- 交接的最终身份判定下移到 ChatService 实际选中身份，避免 UI 投影尚未刷新时创建错误会话；原 stageAttachment 继续检查预期会话。
- 静态检查指出组合函数长度/路由判断复杂度与格式问题，提取文件界面状态、交付状态和固定路由标题表；没有关闭检查。
