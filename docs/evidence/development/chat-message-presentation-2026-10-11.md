# 过程说明与最终答复展示分层

日期：2026-10-11。Owner要求实施已讨论的文字层级，参考DSH与Codex桌面；范围和主流参考取舍见[HXA-271阶段4](../../completion-records/HXA-271.md)。本次仅展示投影/原生Compose，不改数据库、Provider协议、执行/授权/预算。

## 实现与边界

依据协调器原子TEXT/TOOL_CALLS提交识别过程；仅持久成功且存在之后可见回答时可折叠。灰色小字及三行预览，整行标题披露；最终、未分类/流式、失败/取消/恢复/未知状态保留原展示。交互提问Turn保守不弱化，审批/错误/恢复独立。搜索命中展开，原文/消息身份/时间线顺序不改变。复制/分享/分叉/重新生成沿用原消息路径。

较长定义是240字符或4换行的显示阈值，不涉及token额度。不能凭模型措辞推断“最终”或重要性；未确认消息继续完整正常显示。本次不宣称完整Responses phase兼容，亦不推断闭源桌面实现。不含真实模型输入或账号数据。

## 验证

主机入口：

```sh
./gradlew spotlessApply
./gradlew spotlessCheck detekt test \
  :app:lintConsumerDebug :app:lintDeveloperDebug \
  :app:assembleConsumerDebug :app:assembleDeveloperDebug \
  :app:assembleDeveloperDebugAndroidTest -PincludeSpikes=true
./scripts/check-all.sh --source
```
