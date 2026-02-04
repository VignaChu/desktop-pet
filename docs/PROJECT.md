# DesktopPet 主程序项目文档

日期：2026-01-30

本文档面向：
- 想读懂主程序结构的人
- 想扩展插件系统的人
- 想打包发布（jpackage）的维护者

---

## 1. 项目结构（含每个主要文件的作用）

### 1.1 主程序源码（src/main/java）

目录：`src/main/java/fun/vignachu/pet/`

- `Launcher.java`
  - Java 启动入口（main 方法）。用于兼容 jpackage 启动方式，并转发到 JavaFX Application。
- `App.java`
  - JavaFX 应用入口：初始化全局状态/服务，加载 Dashboard（FXML），创建桌宠窗口，安排插件异步加载等。

目录：`src/main/java/fun/vignachu/pet/api/`

- `PetPlugin.java`
  - 插件 API：插件入口接口（`getId/getName/onEnable/onDisable/createConfigPane`）。
- `PetContext.java`
  - 插件运行时上下文：UI 注入、数据/配置目录、跨插件目录解析、文件拖拽 handler、站桩锁定等宿主能力。

目录：`src/main/java/fun/vignachu/pet/controller/`

- `PetController.java`
  - 桌宠窗口控制器：皮肤/帧动画/移动逻辑；右键菜单；文件拖拽事件分发；移动锁定（站桩）。
- `DashboardController.java`
  - 控制台（Dashboard）控制器：插件管理页（导入/刷新/卸载/清空数据/启用禁用/配置按钮等）。

目录：`src/main/java/fun/vignachu/pet/service/`

- `PluginManager.java`
  - 插件生命周期核心：扫描插件目录、导入 jar、启用/禁用、依赖联动、卸载删除目录、Windows 下释放 jar 文件锁。
- `HostPetContext.java`
  - 宿主上下文实现：把 `PetController` 等宿主能力封装为 `PetContext` 对外暴露。
- `ScopedPetContext.java`
  - 插件作用域上下文：把“本插件注入的 UI/handler 句柄”记录到 `PluginWrapper`，用于禁用时回滚。
- `SkinManager.java`
  - 皮肤管理：读取 skin.json、枚举帧图片、默认皮肤选择、图片加载缓存等。

目录：`src/main/java/fun/vignachu/pet/model/`

- `AppState.java`
  - 主程序状态模型（例如当前皮肤/偏好设置等）。
- `SkinData.java`
  - skin.json 的数据模型（皮肤的帧前缀/尺寸等信息）。
- `PluginManifest.java`
  - `plugins/<pluginId>/plugin.json` 的数据模型：作者、发布日期、repo、简介、依赖、默认启用等。
- `PluginWrapper.java`
  - 插件运行时包装：保存 plugin/jar/目录/manifest/enabled；跟踪注入句柄（Tab/状态行/MenuItem/文件拖拽 handler）。

目录：`src/main/java/fun/vignachu/pet/util/`

- `AppPaths.java`
  - 路径规范：以“程序目录”为主（plugins/、skins/ 等）；并提供旧版 AppData 路径用于迁移。
- `CrashLogger.java`
  - 崩溃/运行日志记录（便于定位用户机器上的异常）。
- `ZipUtils.java`
  - 工具类：解压/压缩等（用于导入/资源处理等场景）。

### 1.2 资源与界面（src/main/resources）

- `src/main/resources/fun/vignachu/pet/view/dashboard.fxml`
  - Dashboard（控制台）布局：插件管理页、按钮与容器等。

### 1.3 皮肤资源（skins/）

- `skins/<skinName>/skin.json`
  - 皮肤配置。
- `skins/<skinName>/img/*.png`
  - 帧图片（按前缀 + 数字序号组织）。


### 1.4 发布脚本（scripts/）

- `scripts/release.ps1`
  - 生成 Windows 便携包（jpackage app-image/exe/msi），并把 `dev-plugins/` 中的插件导出到 dist。

---

## 2. 整体运行逻辑（从启动到桌宠出现）

主流程（高层）：

1) `Launcher.main(...)` 启动 JavaFX。
2) `App.start(...)` 初始化 UI：
  - 加载 Dashboard 的 FXML（控制台窗口）。
  - 创建桌宠窗口与 `PetController`。
  - 桌宠窗口优先 show（先渲染占位图，再异步加载皮肤帧并切换）。
3) 初始化 `HostPetContext` 并注入给 `PluginManager`。
4) `PluginManager.loadPlugins()` 扫描 `plugins/<pluginId>/plugin.jar`：
  - 读取/补齐 `plugin.json`。
  - 使用 ServiceLoader 发现 `PetPlugin`。
  - 启用默认插件（`enabledByDefault=true` 且依赖满足）。

关键点：
- 插件的 UI/handler 注入都会被记录，禁用会自动回滚，避免重复叠加。
- 皮肤加载尽量不阻塞 JavaFX 线程：桌宠先出现，再补全真实皮肤。

## 3. 运行与调试

- 运行主程序：
  - `mvn javafx:run`

- 打包主程序 jar：
  - `mvn -DskipTests package`

---

## 4. 插件系统

### 4.1 插件目录结构（运行时）

运行时插件统一放在：`<程序目录>/plugins/`

说明：这里的“程序目录”指 DesktopPet 可执行文件/便携包所在目录（开发模式为项目根目录）。

每个插件一个目录：

```
plugins/<pluginId>/
  plugin.jar
  plugin.json
  config.json
  data/
```

- `pluginId` 来源：宿主会以 **插件声明的 id** 与 **plugin.json.id** 做一致化（必要时会把旧目录迁移到新 id）。

### 4.2 发现机制

- 宿主对每个 `plugin.jar` 创建独立 ClassLoader（child-first）。
- 使用 `ServiceLoader<PetPlugin>` 发现入口类（由 `META-INF/services/fun.vignachu.pet.api.PetPlugin` 声明）。

### 4.3 启用/禁用/卸载

- 启用：
  - 检查 `plugin.json.dependsOn` 依赖是否满足（依赖插件必须已启用）。
  - 使用 `ScopedPetContext` 启用插件，记录其 UI/事件注入句柄。

- 禁用：
  - 先自动禁用“依赖它的插件”（反向依赖联动）。
  - 调用 `PetPlugin.onDisable(context)`。
  - 回滚插件注入（Tab/状态行/MenuItem/文件拖拽 handler）。

- 卸载：
  - 禁用 + 关闭插件 ClassLoader（释放 Windows jar 文件锁）。
  - 删除整个 `plugins/<pluginId>/` 目录。

### 4.4 插件可用能力（PetContext）

- UI 注入：Tab / 状态行 / 右键菜单。
- 数据与配置：`getDataFolder()`、`getPluginFolder()`、`getConfigFile()`。
- 拖拽文件：`addFileDropHandler(...)`。
- 站桩：`setMovementLocked(true/false)`。
- 依赖协作：`resolvePluginFolder/resolvePluginDataFolder`。

补充：跨插件服务注册中心（Service Registry）

- `registerService/unregisterService/getService/getServices`
- 用于“基础插件提供能力，业务插件消费能力”的解耦模式。
- 目前商店插件提供 `EconomyService`（钱包底座），其它插件通过服务修改余额。

---

## 5. 发布（Windows 便携包）

脚本：`scripts/release.ps1`

- 构建主程序 jar + 依赖
- 使用 `jpackage` 生成 `dist/DesktopPet/`（默认 `app-image`）
- 复制默认皮肤 `skins/defo` 到发布目录
- 扫描 `dev-plugins/` 下的插件工程并构建：
  - 导出到 `dist/plugins-<Version>/<pluginId>/plugin.jar + plugin.json`
  - 额外生成 `dist/plugins-<Version>/<pluginId>.zip`（拖拽安装包）

模块打包策略：
- 默认通过 `jdeps` 自动计算主程序模块。
- 同时汇总所有插件 `plugin.json.jdkModules`，作为额外模块加入 `--add-modules`。
- 若 `jdeps` 失败会回退到最小模块集合并追加必要模块。
