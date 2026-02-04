# TODO Notes 插件

- 插件 id：`fun.vignachu.plugin.todo`
- 功能：聊天里快速添加 TODO / 提醒；TODO 列表；用户称呼/头像配置；到点弹窗提醒

构建：在仓库根目录先 `mvn -DskipTests package`，再到本目录执行 `mvn -DskipTests package`。

导出：使用仓库的 `scripts/release.ps1` 会自动构建并导出到 `dist/.../plugins/<pluginId>/`。
