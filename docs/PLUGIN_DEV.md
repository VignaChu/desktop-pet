# DesktopPet 插件开发指南

本指南定义：插件工程结构、主程序与插件之间的接口（API）、插件规范、调试与发布流程。

> 结论先说：
> - 插件建议使用 **fat-jar**（Shade 把第三方依赖打进插件 jar）
> - 宿主使用 **child-first** ClassLoader 加载外部插件（对宿主 API 包走 parent-first）
> - 插件发布既可提供 **plugin.jar**，也可提供 **插件 zip 包**（推荐给用户拖拽安装）

---

## 1. 插件是什么？怎么被主程序发现？

DesktopPet 插件使用 Java 的 `ServiceLoader` 机制发现入口。

你需要：

- 一个实现 `fun.vignachu.pet.api.PetPlugin` 的类
- 一个服务声明文件：
  - 路径：`src/main/resources/META-INF/services/fun.vignachu.pet.api.PetPlugin`
  - 内容：插件入口类的全限定名（一行一个）

示例：

```
my.plugin.MyPlugin
```

主程序会扫描“程序目录”下的 `plugins/` 目录（与程序同目录），按如下结构加载：

```
plugins/<pluginId>/
  plugin.jar
  plugin.json
  config.json
  data/
```

说明：
- 当前版本默认使用“程序目录”的 `plugins/`（便携包友好）。
- 旧版曾使用 `%APPDATA%/DesktopPet/plugins/`。
  - 为了支持“主程序不自带插件、插件独立分发”，宿主**默认不再自动迁移**旧目录插件。
  - 如确实需要迁移：启动前设置 `DESKTOPPET_MIGRATE_LEGACY_PLUGINS=1`，或加 JVM 参数 `-Ddesktoppet.migrateLegacyPlugins=true`。

宿主会对每个 `plugin.jar` 建立独立 ClassLoader，然后 `ServiceLoader.load(PetPlugin.class, classLoader)`。

支持的安装方式：

- 拖拽 **插件 zip 包**（推荐发布形式）：zip 内包含 `plugin.jar` 与 `plugin.json`。

---

## 2. 生命周期（必须知道）

插件生命周期由接口 `PetPlugin` 定义：

- `String getId()`：**稳定插件标识**（默认是实现类全限定名）。用于数据目录隔离、清理/卸载定位。
  - 规范：不要包含版本号；一旦发布尽量别改。
- `String getName()`：展示名称。
- `void onEnable(PetContext context)`：插件启用。
- `default void onDisable(PetContext context)`：插件禁用（可选）。
- `default Node createConfigPane(PetContext context)`：可选配置面板（宿主在插件管理页提供“配置”按钮弹窗展示）。

宿主会负责：

- 在禁用插件时回滚你通过 `PetContext` 注入的 UI（Tab/状态条/菜单项）。
- 在卸载插件时禁用 + 释放 jar 文件锁（Windows 上非常重要）。

插件自己需要负责：

- 停止线程、定时器、后台任务
- 释放文件句柄/网络连接等资源

---

## 3. PetContext（主程序提供给插件的能力）

`fun.vignachu.pet.api.PetContext` 提供：

- `void say(String text)`
  - 让桌宠说话/弹出提示。

- `void addDashboardTab(String title, Node content)`
  - 往“控制台/主页 TabPane”注入一个 Tab（商店、仓库、设置页等）。

- `void addStatusItem(String labelName, Node statusNode)`
  - 往主页的状态监控区域注入一行（比如饥饿度、金钱、疲劳）。

- `void addMenuItem(String title, Runnable action)`
  - 往桌宠右键菜单追加操作入口。

- `File getDataFolder()`
  - 插件专属数据目录（宿主隔离到 `<程序目录>/plugins/<pluginId>/data/`）。

- `default File getPluginFolder()` / `default File getConfigFile()`
  - 插件根目录与配置文件（默认 `<pluginFolder>/config.json`）。

- `default Object addFileDropHandler(Consumer<List<File>> handler)` / `default void removeFileDropHandler(Object handle)`
  - 注册“拖拽文件到桌宠”的处理器。宿主会在插件禁用/卸载时自动回滚。

- `default void setMovementLocked(boolean locked)`
  - 锁定/解锁桌宠移动（例如“打工中站桩”）。

- `default File resolvePluginFolder(String pluginId)` / `default File resolvePluginDataFolder(String pluginId)`
  - 解析其他插件的目录（用于依赖插件协作读写数据）。

- `default String getCurrentPetName()`
  - 当前桌宠显示名（通常来自 `skin.json` 的 meta.name）。

- `default String getCurrentPetId()`
  - 当前桌宠标识（通常是皮肤文件夹名，如 `defo`/`Akong`）。

### 3.1 UI 线程规范（非常重要）

JavaFX 要求：创建/修改 UI 必须在 JavaFX Application Thread。

宿主为了启动不卡 UI，可能在后台线程加载插件，所以：

- 规范：在 `onEnable/onDisable` 里任何 UI 操作都用 `Platform.runLater(...)` 包起来。

### 3.2 跨插件服务（Service Registry）

从近期版本开始，`PetContext` 内置了一个“按类型聚合”的服务注册中心，用于插件之间解耦协作。

常见用法：

- 服务提供方（在 `onEnable` 注册，在 `onDisable` 反注册）：

```java
context.registerService(MyService.class, impl);
// ...
context.unregisterService(MyService.class, impl);
```

- 服务消费方（随用随取，注意可能为 null）：

```java
MyService service = context.getService(MyService.class);
if (service == null) {
  context.say("服务不可用：请启用对应基础插件");
  return;
}
```

推荐约定：

- “基础能力”由一个基础插件提供（例如钱包/经济），其它插件通过服务调用去修改状态。
- 尽量避免跨插件直接读写别人的数据文件（`resolvePluginDataFolder(...)` 仍可用，但应作为最后手段）。

当前已约定的核心服务：

- `EconomyService`：钱包/余额/扣费。
  - 默认由 `fun.vignachu.plugin.shop`（商店插件）提供并持久化。
  - 需要改钱的插件应依赖商店插件（见 `plugin.json.dependsOn`），并只通过 `EconomyService` 改余额。

- `ShopItemProvider`：商品提供者扩展点。
  - 任意插件可注册一个或多个 `ShopItemProvider`，商店插件聚合展示并调用 `purchase(...)`。

---

## 4. 插件工程结构（推荐）

推荐直接复制模板：

- dev-plugins/plugin-template

核心结构：

- `src/main/java/.../MyPlugin.java`：实现 `PetPlugin`
- `src/main/resources/META-INF/services/fun.vignachu.pet.api.PetPlugin`：ServiceLoader 声明
- `pom.xml`：
  - `desktop-pet` 作为 `provided`（只编译，不打包）
  - JavaFX 作为 `provided`
  - 你自己的第三方依赖：正常依赖（会被 shade 打入 fat-jar）
  - `maven-shade-plugin`：生成 fat-jar，保留 `META-INF/services`

### 4.1 plugin.json 字段（新增 jdkModules）

`plugins/<pluginId>/plugin.json` 是插件清单，示例：

```json
{
  "id": "fun.vignachu.plugin.systemhealth",
  "name": "系统状态与健康",
  "description": "展示 CPU/内存/磁盘等系统状态。",
  "dependsOn": [],
  "jdkModules": ["jdk.management"],
  "enabledByDefault": true
}
```

说明：
- `dependsOn`：插件依赖（启用时自动联动）。
- `jdkModules`：**JDK 模块名**，用于打包脚本的 `--add-modules` 自动汇总。
  - 只有使用到 JDK 模块（非第三方 jar）时需要填写。

---

## 5. 数据存储规范（按插件、按桌宠隔离）

宿主提供：

- `context.getDataFolder()` → 插件专属目录

推荐插件内部再做一层“按桌宠分区”：

- 文件：`pets.json`
- 结构：`Map<petName, YourState>`

好处：

- 同一个插件支持多只桌宠，数据互不干扰
- 切换桌宠时只切换 key，不需要换文件

同时建议：

- 写入用“原子替换”（先写临时文件再替换）以降低断电/崩溃导致的数据损坏概率

---

## 6. 插件 ID 规范（强烈建议遵守）

`PetPlugin.getId()` 是插件稳定标识，影响：

- `getDataFolder()` 的路径
- 插件数据清理/卸载定位

规范：

- 用反向域名或固定字符串：`com.yourname.pet.work`
- 不要包含版本号
- 不要依赖 jar 文件名（避免升级换包名导致数据丢失）

---

## 7. 开发/调试流程

### 7.1 第一次开发：让插件能编译引用宿主 API

两种方式二选一：

- 方式 A（仓库内开发，推荐）：先构建主程序 jar，让插件通过 `systemPath` 直接引用：

```bash
cd f:/desktop-pet
mvn -DskipTests clean package
```

- 方式 B（仓库外开发/独立工程）：把 API 安装到本地 Maven 仓库，插件用 `provided` 正常依赖：

```bash
cd f:/desktop-pet
mvn -DskipTests install
```

### 7.2 构建插件

在你的插件工程目录执行：

```bash
mvn -DskipTests clean package
```

输出是一个 fat-jar。

### 7.3 安装插件（开发环境）

把插件放到（新结构）：

```
plugins/<pluginId>/
  plugin.jar
  plugin.json
```

然后在主程序“插件管理”页点击“刷新”。

---

## 8. 发布规范

推荐发布两种产物：

- `plugins/<pluginId>/plugin.jar + plugin.json`
- `<pluginId>.zip`（拖拽安装包）

版本号可体现在 jar 文件名或发布说明中，但不要影响 `getId()`。

---

## 9. 常见坑

- UI 卡死：不要在 `onEnable` 里做耗时 IO；用后台线程 + `Platform.runLater` 更新 UI。
- 资源泄露：启用后启动线程/定时器，一定要在 `onDisable` 停掉。
- 依赖冲突：务必 fat-jar + 宿主 child-first（当前宿主已支持）。
- 数据目录变化：不要用 jar 文件名当唯一 ID；用 `getId()`。
- JDK 模块缺失：若运行时报 `NoClassDefFoundError`（如 `java.util.logging.Logger`），
  请在 `plugin.json.jdkModules` 中声明对应模块，并重新打包主程序。

---

## 10. 商店/钱包接入（推荐做法）

如果你的插件需要“卖东西/扣钱/奖励金币”，推荐按以下方式对接：

1) 在 `plugin.json.dependsOn` 里声明依赖 `fun.vignachu.plugin.shop`（钱包底座）。
2) 只通过 `EconomyService` 改钱，不直接写其它插件的 `pets.json.money`。
3) 通过注册 `ShopItemProvider` 向商店提供商品。

### 10.1 如何修改钱（EconomyService）

商店插件会注册 `EconomyService`。你需要在 `onEnable` 中获取服务并调用：

```java
EconomyService economy = context.getService(EconomyService.class);
if (economy == null) {
  context.say("商店插件未启用，无法修改钱包。");
  return;
}

// 增加余额
economy.add(100);

// 扣费（不足时返回 false）
boolean ok = economy.spend(50);
if (!ok) {
  context.say("余额不足");
}

// 读取余额
long money = economy.getBalance();
```

注意：
- 余额与持久化由商店插件负责，你不需要自己存储。
- 不要直接读写商店插件的数据文件。

### 10.2 如何添加商品（ShopItemProvider）

商店插件会聚合所有 `ShopItemProvider` 提供的商品。你的插件需要在 `onEnable` 中注册：

```java
ShopItemProvider provider = () -> List.of(
  new ShopItem(
    "my-item-1",
    "能量饮料",
    20,
    "增加一点饱食度",
    "🥤" // icon 可选，推荐用 emoji
  )
);
context.registerService(ShopItemProvider.class, provider);
```

并实现购买逻辑：

```java
ShopItemProvider provider = () -> List.of(
  new ShopItem("my-item-1", "能量饮料", 20, "增加一点饱食度", "🥤")
    .onPurchase(petId -> {
      // 购买成功后的业务逻辑
      // 例如：增加饱食度 / 解锁动作 / 写入你的插件数据
      return true;
    })
);
context.registerService(ShopItemProvider.class, provider);
```

注意：
- 商品的扣费由商店插件统一处理（通过 EconomyService）。
- 你的 `onPurchase` 只负责“扣费成功后的效果”。

### 10.3 依赖与启用联动

如果你的插件依赖商店，请确保：

- `plugin.json.dependsOn` 包含 `fun.vignachu.plugin.shop`
- 你的插件在 `onEnable` 获取 `EconomyService` 失败时要给出提示，并避免继续逻辑。


