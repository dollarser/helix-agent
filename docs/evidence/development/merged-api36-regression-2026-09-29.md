# main 整合后的 API36 回归

输入缓存的 Activity 恢复缺少会话身份校验，修复及单元测试见[缺陷记录](../../bug-fixes/2026-09-29-composer-restored-session.md)。其他修改是测试首次启动准备、缓存夹具、渠道权限页预期与旧恢复 oracle 对齐，没有放宽权限或未知副作用语义。
