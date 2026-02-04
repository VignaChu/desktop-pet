# DesktopPet 插件模板（plugin-template）

这个目录是“可复制”的插件工程模板，默认配置为 **fat-jar**：插件自带第三方依赖，不依赖主程序的依赖版本。

## 快速开始

1. 先准备宿主 API（两种方式二选一）：

- 方式 A（仓库内开发，推荐）：构建主程序 jar（模板默认通过 `systemPath` 引用它）

```bash
cd f:/desktop-pet
mvn -DskipTests clean package
```

- 方式 B（仓库外开发/独立工程）：把 API 安装到本地 Maven 仓库（然后把模板 pom 改回 `provided` 依赖）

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

4. 安装插件（新结构，程序同目录）：

```
plugins/<pluginId>/
	plugin.jar
	plugin.json
```

说明：旧版曾使用 `%APPDATA%/DesktopPet/plugins/`，宿主启动时会尝试迁移到程序目录下的 `plugins/`。

## 文档

更完整的接口说明、规范与踩坑：

- 见 docs/PLUGIN_DEV.md
