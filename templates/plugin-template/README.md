# DesktopPet 插件模板（已迁移）

本模板的“主位置”已迁移到 `dev-plugins/plugin-template/`。

- 如果你是要开发插件：请以 `dev-plugins/plugin-template/` 为准（推荐复制到仓库外单独维护）。
- 本目录保留仅用于兼容旧路径与历史记录。

## 快速开始

1. 在主程序目录先安装 API 到本地 Maven 仓库：

```bash
cd f:/desktop-pet
mvn -DskipTests install
```

2. 复制本模板目录到你自己的插件目录（建议仓库外单独放一份）：

- 把 `groupId/artifactId/version` 改成你的
- 修改 `MyPlugin.java` 的包名、类名、`getId()`

3. 构建插件 fat-jar：

```bash
cd dev-plugins/plugin-template
mvn -DskipTests clean package
```

4. 把生成的 jar 放入：

- 当前版本默认：程序同目录的 `plugins/`（新结构见 docs/PLUGIN_DEV.md）。
- 旧版：`%APPDATA%/DesktopPet/plugins/`（宿主启动时会尝试迁移）。

## 文档

更完整的接口说明、规范与踩坑：

- 见 docs/PLUGIN_DEV.md
