package fun.vignachu.pet.service;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.ObjectMapper;

import fun.vignachu.pet.api.PetContext;
import fun.vignachu.pet.api.PetPlugin;
import fun.vignachu.pet.model.PluginManifest;
import fun.vignachu.pet.model.PluginWrapper;
import fun.vignachu.pet.util.AppPaths;
import fun.vignachu.pet.util.CrashLogger;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

public class PluginManager {
    private static final PluginManager INSTANCE = new PluginManager();
    public static PluginManager getInstance() {
        return INSTANCE;
    }

    private static final String PROP_MIGRATE_LEGACY_PLUGINS = "desktoppet.migrateLegacyPlugins";
    private static final String ENV_MIGRATE_LEGACY_PLUGINS = "DESKTOPPET_MIGRATE_LEGACY_PLUGINS";

    private static final String PROP_DEBUG_PLUGINS = "desktoppet.debugPlugins";
    private static final String ENV_DEBUG_PLUGINS = "DESKTOPPET_DEBUG_PLUGINS";

    private final File pluginsDir = AppPaths.getPluginsDir();
    // 使用 extractor 使 ObservableList 能监听 PluginWrapper 的 enabled 属性变化
    private final ObservableList<PluginWrapper> pluginList = FXCollections.observableArrayList(
        wrapper -> new javafx.beans.Observable[] { wrapper.enabledProperty() }
    );
    // 运行时的真实插件集合（用于依赖判断等逻辑）。
    // 注意：pluginList 是给 JavaFX UI 绑定用的 ObservableList，不能在后台线程里随便改。
    private final List<PluginWrapper> loadedPlugins = new ArrayList<>();
    private PetContext context;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // jar -> classloader (to support unloading/closing on Windows)
    private final Map<File, URLClassLoader> jarClassLoaders = new HashMap<>();
    private final Map<File, Integer> jarRefCounts = new HashMap<>();

    // 插件生命周期锁：避免“扫描/默认启用/用户勾选/重载”并发导致状态错乱与重复注入。
    private final Object lifecycleLock = new Object();

    public void setContext(PetContext context) {
        this.context = context;
    }

    public ObservableList<PluginWrapper> getPluginList() {
        return pluginList;
    }

    private List<PluginWrapper> snapshotLoadedPlugins() {
        synchronized (loadedPlugins) {
            return new ArrayList<>(loadedPlugins);
        }
    }

    private void setLoadedPlugins(List<PluginWrapper> plugins) {
        synchronized (loadedPlugins) {
            loadedPlugins.clear();
            if (plugins != null) loadedPlugins.addAll(plugins);
        }

        // UI list 必须在 FX 线程更新
        runOnFx(() -> {
            pluginList.setAll(plugins == null ? List.of() : plugins);
        });
    }

    private void removeLoadedPlugin(PluginWrapper wrapper) {
        if (wrapper == null) return;
        synchronized (loadedPlugins) {
            loadedPlugins.remove(wrapper);
        }
        runOnFx(() -> pluginList.remove(wrapper));
    }

    private void runOnFx(Runnable r) {
        if (r == null) return;
        if (Platform.isFxApplicationThread()) {
            r.run();
        } else {
            Platform.runLater(r);
        }
    }

    private void debugPluginsLog(String message) {
        if (!isDebugPluginsEnabled()) return;
        if (message == null) return;
        System.out.println(message);
        try {
            CrashLogger.info(message);
        } catch (Exception ignored) {
        }
    }

    /**
     * 在 JavaFX 线程执行并等待结束。
     * 目的：插件 onEnable/onDisable 中可能会创建 AnimationTimer/Node 等，必须在 FX 线程运行。
     */
    private void runOnFxAndWait(Runnable r) {
        if (r == null) return;
        if (Platform.isFxApplicationThread()) {
            r.run();
            return;
        }

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        Platform.runLater(() -> {
            try {
                r.run();
            } catch (Throwable t) {
                error.set(t);
            } finally {
                latch.countDown();
            }
        });

        try {
            // 避免极端情况下永久卡死：给一个较宽松的等待。
            if (!latch.await(60, TimeUnit.SECONDS)) {
                throw new IllegalStateException("插件操作超时（可能卡在 onEnable/onDisable）：" + r);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("插件操作被中断", e);
        }

        Throwable t = error.get();
        if (t != null) {
            if (t instanceof RuntimeException re) throw re;
            if (t instanceof Error er) throw er;
            throw new RuntimeException(t);
        }
    }

    /**
     * 获取该插件的作用域上下文（用于配置界面等场景）。
     */
    public PetContext createPluginContext(PluginWrapper wrapper) {
        if (context == null) {
            throw new IllegalStateException("PetContext 未初始化，请先调用 setContext(...)");
        }
        HostPetContext host = (context instanceof HostPetContext) ? (HostPetContext) context : null;
        return (host != null) ? new ScopedPetContext(host, wrapper) : context;
    }

    // ✅ 核心：扫描并加载外部插件文件
    public void loadPlugins() {
        synchronized (lifecycleLock) {
            unloadAllPlugins();
            setLoadedPlugins(List.of());
            File dir = pluginsDir;
            if (!dir.exists()) dir.mkdirs();

            if (isDebugPluginsEnabled()) {
                debugPluginsLog("[PluginManager] pluginsDir=" + dir.getAbsolutePath());
            }

            // 兼容清理/迁移：极老版本会把 WorkPlugin 的状态写在 plugins/data/data.json
            migrateLegacyRootDataJsonIfNeeded(dir);

        // 迁移：旧版本插件在 %APPDATA% 下（通常是 C 盘）。
        // 注意：为了支持“主程序不自带插件、插件独立分发”，该迁移默认关闭。
        // 如需迁移，请设置系统属性或环境变量：
        // -Ddesktoppet.migrateLegacyPlugins=true 或 DESKTOPPET_MIGRATE_LEGACY_PLUGINS=1
            if (isLegacyPluginMigrationEnabled()) {
                migrateLegacyAppDataPluginsIfNeeded(dir);
            }

        // 兼容：如果用户仍把旧版插件文件直接扔在 plugins 根目录，自动迁移为 plugins/<pluginId>/plugin.jar
            migrateLegacyLooseJars(dir);

        // 新结构：plugins/<pluginId>/plugin.jar
            File[] children = dir.listFiles(File::isDirectory);
            if (children == null || children.length == 0) {
                System.out.println("plugins 文件夹没有可用的插件目录。");
                return;
            }

            List<PluginWrapper> newlyLoaded = new ArrayList<>();
            Set<String> loadedIds = new HashSet<>();
            Set<String> processedDirs = new HashSet<>();

            for (File pluginDir : children) {
                File jar = new File(pluginDir, "plugin.jar");
                if (!jar.exists()) continue;
                loadSinglePluginFolder(pluginDir, jar, newlyLoaded, loadedIds, processedDirs);
            }

            // 先把“发现到的插件列表”同步到 UI
            setLoadedPlugins(newlyLoaded);

            if (isDebugPluginsEnabled()) {
                debugPluginsLog("[PluginManager] discoveredPlugins=" + newlyLoaded.stream()
                    .map(w -> w.getId() + ":" + (w.isEnabled() ? "on" : "off"))
                    .toList());
            }

            // 按 manifest.enabledByDefault 自动启用（同时会检查依赖）
            enableDefaultPluginsInOrder();

            // 默认启用会改变 wrapper.enabled，但 wrapper 不是 JavaFX Property，ListView 不会自动刷新。
            // 这里通过重新 setAll 触发一次 UI 更新，保证勾选状态与真实启用一致。
            runOnFx(() -> pluginList.setAll(snapshotLoadedPlugins()));

            if (isDebugPluginsEnabled()) {
                debugPluginsLog("[PluginManager] afterDefaultEnable=" + snapshotLoadedPlugins().stream()
                        .map(w -> w.getId() + ":" + (w.isEnabled() ? "on" : "off"))
                        .toList());
            }
        }
    }

    private void migrateLegacyRootDataJsonIfNeeded(File pluginsDir) {
        try {
            if (pluginsDir == null) return;

            File legacyDataDir = new File(pluginsDir, "data");
            File legacyFile = new File(legacyDataDir, "data.json");
            if (!legacyFile.exists() || !legacyFile.isFile()) return;

            // 新版 WorkPlugin 的数据：plugins/fun.vignachu.plugin.work/data/pets.json
            String workId = "fun.vignachu.plugin.work";
            File workDataDir = AppPaths.getPluginDataDir(workId);
            if (!workDataDir.exists()) workDataDir.mkdirs();

            // Always move legacy file into the corresponding plugin folder to avoid leaving
            // a confusing plugins/data/ directory around.
            Path archiveTarget = workDataDir.toPath().resolve("legacy-data.json");
            if (Files.exists(archiveTarget)) {
                archiveTarget = workDataDir.toPath().resolve("legacy-data-" + System.currentTimeMillis() + ".json");
            }

            File target = new File(workDataDir, "pets.json");
            if (target.exists()) {
                // 已有新数据，就不覆盖；但会把 legacy 文件移到 WorkPlugin 的 data/ 下方便用户查看/手动处理。
                try {
                    Files.move(legacyFile.toPath(), archiveTarget, StandardCopyOption.REPLACE_EXISTING);
                    System.out.println("检测到旧版 data.json，已归档到 WorkPlugin data 目录：" + archiveTarget.toFile());
                    try {
                        // try cleanup empty plugins/data directory
                        File[] remains = legacyDataDir.listFiles();
                        if (remains == null || remains.length == 0) {
                            Files.deleteIfExists(legacyDataDir.toPath());
                        }
                    } catch (Exception ignored) {
                    }
                } catch (Exception e) {
                    System.out.println("检测到旧版 data.json，但归档失败（将保留原文件）：" + legacyFile);
                }
                return;
            }

            // legacy 格式：{"fatigue":44.0,"money":76.65,"hunger":81.5}
            @SuppressWarnings("unchecked")
            Map<String, Object> legacy = MAPPER.readValue(legacyFile, Map.class);
            double money = readDouble(legacy.get("money"), 0);
            double hunger = readDouble(legacy.get("hunger"), 100);
            double fatigue = readDouble(legacy.get("fatigue"), 0);

            Map<String, Object> stats = new HashMap<>();
            stats.put("money", money);
            stats.put("hunger", hunger);
            stats.put("fatigue", fatigue);

            Map<String, Object> all = new HashMap<>();
            all.put("default", stats);

            MAPPER.writerWithDefaultPrettyPrinter().writeValue(target, all);
            System.out.println("已迁移旧版 WorkPlugin 数据到：" + target);

            // Archive the original legacy file into WorkPlugin folder.
            try {
                Files.move(legacyFile.toPath(), archiveTarget, StandardCopyOption.REPLACE_EXISTING);
                System.out.println("已将旧版 data.json 归档到：" + archiveTarget.toFile());
                try {
                    File[] remains = legacyDataDir.listFiles();
                    if (remains == null || remains.length == 0) {
                        Files.deleteIfExists(legacyDataDir.toPath());
                    }
                } catch (Exception ignored) {
                }
            } catch (Exception ignored) {
            }
        } catch (Exception ignored) {
        }
    }

    private static boolean isLegacyPluginMigrationEnabled() {
        String v = System.getProperty(PROP_MIGRATE_LEGACY_PLUGINS);
        if (v == null || v.isBlank()) v = System.getenv(ENV_MIGRATE_LEGACY_PLUGINS);
        if (v == null) return false;
        v = v.trim();
        return "1".equals(v) || "true".equalsIgnoreCase(v) || "yes".equalsIgnoreCase(v) || "on".equalsIgnoreCase(v);
    }

    private static boolean isDebugPluginsEnabled() {
        String v = System.getProperty(PROP_DEBUG_PLUGINS);
        if (v == null || v.isBlank()) v = System.getenv(ENV_DEBUG_PLUGINS);
        if (v == null) return false;
        v = v.trim();
        return "1".equals(v) || "true".equalsIgnoreCase(v) || "yes".equalsIgnoreCase(v) || "on".equalsIgnoreCase(v);
    }

    private static double readDouble(Object v, double def) {
        if (v == null) return def;
        if (v instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(String.valueOf(v));
        } catch (Exception e) {
            return def;
        }
    }

    private void migrateLegacyAppDataPluginsIfNeeded(File newPluginsDir) {
        try {
            File legacy = AppPaths.getLegacyPluginsDir();
            if (legacy == null || !legacy.exists() || !legacy.isDirectory()) return;
            if (newPluginsDir == null) return;

            // 如果新旧目录是同一个位置，则不处理
            try {
                if (legacy.getCanonicalFile().equals(newPluginsDir.getCanonicalFile())) return;
            } catch (IOException ignored) {
            }

            File[] legacyChildren = legacy.listFiles(File::isDirectory);
            if (legacyChildren == null || legacyChildren.length == 0) return;

            // 只在“新目录基本为空”时自动迁移，避免覆盖用户已经手动整理的新目录
            File[] newChildren = newPluginsDir.listFiles();
            boolean newDirEmpty = (newChildren == null || newChildren.length == 0);
            if (!newDirEmpty) return;

            System.out.println("检测到旧版插件目录（AppData），开始迁移到程序目录下的 plugins/ ...");
            for (File child : legacyChildren) {
                if (child == null) continue;
                File dst = new File(newPluginsDir, child.getName());
                if (dst.exists()) continue;
                try {
                    Files.move(child.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING);
                } catch (Exception e) {
                    // move 失败就 copy（尽量不阻塞启动）
                    try {
                        copyDir(child.toPath(), dst.toPath());
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void copyDir(Path src, Path dst) throws Exception {
        if (src == null || dst == null) return;
        if (!Files.exists(src)) return;
        Files.walk(src).forEach(p -> {
            try {
                Path rel = src.relativize(p);
                Path out = dst.resolve(rel);
                if (Files.isDirectory(p)) {
                    if (!Files.exists(out)) Files.createDirectories(out);
                } else {
                    if (!Files.exists(out.getParent())) Files.createDirectories(out.getParent());
                    Files.copy(p, out, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (Exception ignored) {
            }
        });
    }

    /**
     * 导入插件包：创建 plugins/<pluginId>/ 并写入 plugin.jar + plugin.json。
     */
    public String importPluginJar(File sourceJar) throws Exception {
        Objects.requireNonNull(sourceJar, "sourceJar");
        System.out.println("[PluginManager] 准备导入: " + sourceJar.getAbsolutePath());
        if (!sourceJar.exists() || !sourceJar.isFile()) {
            throw new IllegalArgumentException("插件文件不存在: " + sourceJar);
        }
        if (!sourceJar.getName().toLowerCase().endsWith(".jar")) {
            throw new IllegalArgumentException("仅支持 .zip 插件包或 .jar 插件文件: " + sourceJar.getName());
        }

        // 若用户导入的是“插件目录里的 plugin.jar”，通常同目录会带 plugin.json（包含 dependsOn 等元数据）。
        // 之前只导入 jar 会导致依赖信息丢失，从而出现“缺依赖也能启用/仍然生效”的问题。
        File adjacentManifestFile = null;
        try {
            File parent = sourceJar.getParentFile();
            if (parent != null) {
                File f = new File(parent, "plugin.json");
                if (f.exists() && f.isFile()) {
                    adjacentManifestFile = f;
                }
            }
        } catch (Exception ignored) {
        }

        PluginManifest adjacentManifest = (adjacentManifestFile == null) ? null : readManifest(adjacentManifestFile);

        PluginInfo info = null;
        if (adjacentManifest == null) {
            System.out.println("[PluginManager] 未发现相邻 plugin.json，尝试探测插件元信息...");
            info = inspectJar(sourceJar);
            System.out.println("[PluginManager] 探测结果: id=" + (info == null ? "" : info.id)
                + ", name=" + (info == null ? "" : info.name));
        }
        // 目录/存储的稳定 id：优先使用相邻 plugin.json 的 id，其次 jar 声明 id，再兜底 jar 名。
        String pluginId = (adjacentManifest != null && adjacentManifest.id != null && !adjacentManifest.id.isBlank())
                ? adjacentManifest.id
                : ((info != null && info.id != null && !info.id.isBlank()) ? info.id : stripJarExtension(sourceJar.getName()));
        String pluginName = (info != null) ? info.name : null;

        File pluginDir = AppPaths.getPluginDir(pluginId);
        System.out.println("[PluginManager] 导入插件: " + sourceJar.getAbsolutePath());
        System.out.println("[PluginManager] 目标目录: " + pluginDir.getAbsolutePath());
        if (!pluginDir.exists()) {
            boolean created = pluginDir.mkdirs();
            System.out.println("[PluginManager] 创建目录: " + created);
        }

        File targetJar = new File(pluginDir, "plugin.jar");
        Files.copy(sourceJar.toPath(), targetJar.toPath(), StandardCopyOption.REPLACE_EXISTING);
        System.out.println("[PluginManager] 已写入: " + targetJar.getAbsolutePath());
        if (!targetJar.exists() || !targetJar.isFile()) {
            throw new IOException("写入失败: " + targetJar.getAbsolutePath());
        }

        // plugin.json：
        // 1) 若目标目录已有 plugin.json（用户已安装过），保留用户字段；
        // 2) 否则优先使用相邻 plugin.json（保留 dependsOn 等元数据）；
        // 3) 否则生成一个最小 manifest。
        File manifestFile = AppPaths.getPluginManifestFile(pluginId);
        PluginManifest manifest = readManifest(manifestFile);
        if (manifest == null) {
            manifest = (adjacentManifest != null) ? adjacentManifest : new PluginManifest();
        }
        if (manifest.id == null || manifest.id.isBlank()) manifest.id = pluginId;
        if (manifest.name == null || manifest.name.isBlank()) manifest.name = (pluginName == null || pluginName.isBlank()) ? pluginId : pluginName;
        if (manifest.dependsOn == null) manifest.dependsOn = new ArrayList<>();
        applyBuiltinDependencyDefaults(manifest, pluginId);
        normalizeDependsOn(manifest.dependsOn, pluginId);

        // ✅ 导入默认不启用：避免“刚导入就生效/缺依赖也生效”，由用户在 UI 勾选后再启用（会检查 dependsOn）。
        manifest.enabledByDefault = false;
        writeManifest(manifestFile, manifest);
        return pluginId;
    }

    /**
     * 卸载插件：禁用、释放 jar 锁、删除整个 plugins/<pluginId>/ 文件夹。
     */
    public void uninstallPlugin(PluginWrapper wrapper) throws Exception {
        if (wrapper == null) return;
        unloadPlugin(wrapper);
        File dir = wrapper.getPluginDir();
        if (dir != null && dir.exists()) {
            deleteRecursively(dir.toPath());
        }
    }

    /**
     * 彻底卸载（禁用+释放 jar 文件锁）。用于刷新或卸载。
     */
    public void unloadPlugin(PluginWrapper wrapper) {
        if (wrapper == null) return;
        try {
            if (wrapper.isEnabled()) {
                togglePlugin(wrapper, false);
            }
        } catch (Exception ignored) {
        }

        File jar = wrapper.getJarFile();
        if (jar != null) {
            decrementAndMaybeCloseJarLoader(jar);
        }

        removeLoadedPlugin(wrapper);
    }

    private void unloadAllPlugins() {
        // 先禁用（回滚 UI 注入），再释放 classloader
        // 注意：不能只按 wrapper.isEnabled() 来决定是否调用 onDisable。
        // 因为若插件 onEnable 过程中抛异常，可能已经注册了服务/注入了 UI，但 enabled 仍为 false。
        // 重载时若跳过 onDisable，会导致：
        // - 商店内容/状态栏/Tab 叠加
        // - 服务注册重复（ShopItemProvider 等）
        List<PluginWrapper> snapshot = snapshotLoadedPlugins();
        for (PluginWrapper wrapper : snapshot) {
            try {
                // 尽力清理：即使 enabled=false，也尝试走 disable 流程。
                togglePluginInternal(wrapper, false, new HashSet<>());
            } catch (Exception ignored) {
            }
        }

        // 释放所有外部 jar classloader
        for (var entry : new ArrayList<>(jarClassLoaders.entrySet())) {
            closeQuietly(entry.getValue());
        }
        jarClassLoaders.clear();
        jarRefCounts.clear();
    }

    public File getPluginsDir() {
        return pluginsDir;
    }

    private void loadSinglePluginFolder(File pluginDir, File jarFile, List<PluginWrapper> outList,
                                        Set<String> loadedIds, Set<String> processedDirs) {
        try {
            System.out.println("发现插件: " + pluginDir.getName() + " -> " + jarFile.getPath());

            // 读取/生成 manifest
            File manifestFile = new File(pluginDir, "plugin.json");
            PluginManifest manifest = readManifest(manifestFile);
            if (manifest == null) {
                manifest = new PluginManifest();
                manifest.enabledByDefault = true;
            }

            // 先轻量探测 jar 内声明的 id/name（使用临时 classloader，避免正式 loader 提前锁 jar）
            PluginInfo info = inspectJar(jarFile);
            String declaredId = (info == null) ? "" : safe(info.id);
            String declaredName = (info == null) ? "" : safe(info.name);

                // 规范化：运行时以 plugin.json.id 为准（便于依赖/存储/卸载一致）。
                // 若 plugin.json 没写，则退回到插件声明的 getId()，再退回目录名。
                String manifestId = normalizePluginId(manifest.id);
                String declaredIdNorm = normalizePluginId(declaredId);
                boolean idMismatch = false;
                String effectiveId;
                if (!manifestId.isBlank() && (declaredIdNorm.isBlank() || manifestId.equals(declaredIdNorm))) {
                    effectiveId = manifestId;
                } else if (!declaredIdNorm.isBlank()) {
                    effectiveId = declaredIdNorm;
                    idMismatch = !manifestId.isBlank() && !manifestId.equals(declaredIdNorm);
                    System.out.println("⚠️ plugin.json id 与插件声明不一致，已使用插件声明 id: "
                            + declaredIdNorm + " (原 manifest.id=" + safe(manifest.id) + ")");
                } else {
                    effectiveId = pluginDir.getName();
                }

                // 兼容：历史版本 WorkPlugin 使用了旧 id，这里自动迁移到新 id。
                if ("fun.vignachu.pet.plugin.WorkPlugin".equals(effectiveId)) {
                effectiveId = "fun.vignachu.plugin.work";
                }

            // 目录去重（避免旧目录迁移后被再次扫描）
            if (processedDirs != null) {
                String canon = safeCanonicalPath(pluginDir);
                if (!canon.isBlank() && processedDirs.contains(canon)) {
                    System.out.println("⚠️ 跳过重复插件目录: " + canon);
                    return;
                }
            }

            // 若目录名/manifest.id 与声明 id 不一致，则迁移到 plugins/<effectiveId>/
            File targetDir = AppPaths.getPluginDir(effectiveId);
            if (!sameFile(pluginDir, targetDir)) {
                migratePluginDirectory(pluginDir.toPath(), targetDir.toPath());
                pluginDir = targetDir;
                jarFile = new File(pluginDir, "plugin.jar");
                manifestFile = new File(pluginDir, "plugin.json");
            }

            if (processedDirs != null) {
                String canon = safeCanonicalPath(pluginDir);
                if (!canon.isBlank()) processedDirs.add(canon);
            }

            // ID 去重：同一插件 ID 只允许加载一次
            if (loadedIds != null) {
                if (loadedIds.contains(effectiveId)) {
                    System.out.println("⚠️ 跳过重复插件ID: " + effectiveId + " (目录: " + pluginDir.getName() + ")");
                    return;
                }
            }

            // 补齐并写回 manifest
            if (manifest.id == null || manifest.id.isBlank()) manifest.id = effectiveId;
            if (!normalizePluginId(manifest.id).equals(effectiveId)) manifest.id = effectiveId;
            if (manifest.name == null || manifest.name.isBlank() || idMismatch) {
                if (!declaredName.isBlank()) {
                    manifest.name = declaredName;
                } else if (manifest.name == null || manifest.name.isBlank()) {
                    manifest.name = effectiveId;
                }
            }
            if (manifest.dependsOn == null) manifest.dependsOn = new ArrayList<>();
            if (manifest.enabledByDefault == null) manifest.enabledByDefault = true;
            applyBuiltinDependencyDefaults(manifest, effectiveId);
            normalizeDependsOn(manifest.dependsOn, effectiveId);
            writeManifest(manifestFile, manifest);

            // 创建类加载器 (URLClassLoader)
            URL[] urls = { jarFile.toURI().toURL() };
            // 使用 child-first，确保插件即使和宿主存在同名依赖，也优先使用自己打包的依赖。
            URLClassLoader ucl = new ChildFirstURLClassLoader(urls, getClass().getClassLoader());
            jarClassLoaders.put(jarFile, ucl);

            // 使用 ServiceLoader 查找插件入口 (META-INF/services/...)
            System.out.println("[PluginManager] 开始 ServiceLoader: " + jarFile.getName());
            boolean found = false;
            boolean loadedOne = false;
            try {
                ServiceLoader<PetPlugin> loader = ServiceLoader.load(PetPlugin.class, ucl);
                for (PetPlugin plugin : loader) {
                    found = true;
                    if (loadedOne) {
                        System.out.println("⚠️ 一个插件包中发现多个 PetPlugin，已跳过: " + plugin.getClass().getName());
                        continue;
                    }
                    try {
                        // manifest 已在加载前完成一致化，这里只做补偿（防御插件抛异常）
                        if (manifest.name == null || manifest.name.isBlank()) {
                            manifest.name = safe(plugin.getName());
                            writeManifest(manifestFile, manifest);
                        }

                        PluginWrapper wrapper = new PluginWrapper(plugin, jarFile, pluginDir, manifest);
                        jarRefCounts.put(jarFile, jarRefCounts.getOrDefault(jarFile, 0) + 1);
                        if (outList != null) {
                            outList.add(wrapper);
                        }
                        if (loadedIds != null) loadedIds.add(effectiveId);
                        loadedOne = true;
                        System.out.println("✅ 成功加载插件: " + plugin.getName());
                    } catch (Throwable t) {
                        System.err.println("❌ 插件实例化失败: " + plugin.getClass().getName() + " -> " + t.getMessage());
                        t.printStackTrace();
                    }
                }
            } catch (java.util.ServiceConfigurationError sce) {
                System.err.println("⚠️ ServiceLoader 失败，尝试手动解析服务文件: " + sce.getMessage());
            }

            if (!found) {
                List<String> providers = readServiceProviderClassNames(ucl);
                if (!providers.isEmpty()) {
                    found = true;
                    for (String className : providers) {
                        if (loadedOne) break;
                        try {
                            Class<?> cls = Class.forName(className, true, ucl);
                            if (!PetPlugin.class.isAssignableFrom(cls)) {
                                System.err.println("⚠️ 服务声明不是 PetPlugin: " + className);
                                continue;
                            }
                            PetPlugin plugin = (PetPlugin) cls.getDeclaredConstructor().newInstance();
                            if (manifest.name == null || manifest.name.isBlank()) {
                                manifest.name = safe(plugin.getName());
                                writeManifest(manifestFile, manifest);
                            }
                            PluginWrapper wrapper = new PluginWrapper(plugin, jarFile, pluginDir, manifest);
                            jarRefCounts.put(jarFile, jarRefCounts.getOrDefault(jarFile, 0) + 1);
                            if (outList != null) outList.add(wrapper);
                            if (loadedIds != null) loadedIds.add(effectiveId);
                            loadedOne = true;
                            System.out.println("✅ 成功加载插件(手动): " + plugin.getName());
                        } catch (Throwable t) {
                            System.err.println("❌ 手动加载失败: " + className + " -> " + t.getMessage());
                            t.printStackTrace();
                        }
                    }
                }
            }

            if (!found) {
                System.out.println("⚠️ 插件包内未发现 PetPlugin(ServiceLoader)。请检查 META-INF/services 配置: " + jarFile.getName());
                decrementAndMaybeCloseJarLoader(jarFile);
            }
        } catch (Throwable t) {
            System.err.println("❌ 加载失败: " + jarFile.getName() + " -> " + t.getMessage());
            t.printStackTrace();
            decrementAndMaybeCloseJarLoader(jarFile);
        }
    }

    private boolean sameFile(File a, File b) {
        if (a == null || b == null) return false;
        try {
            return a.getCanonicalFile().equals(b.getCanonicalFile());
        } catch (IOException e) {
            return a.equals(b);
        }
    }

    /**
     * 迁移插件目录：把旧目录内容合并到新目录（plugin.jar/plugin.json/config.json/data 等），然后删除旧目录。
     * 该操作必须在创建正式 URLClassLoader 之前执行，避免 Windows 下 jar 被锁无法移动。
     */
    private void migratePluginDirectory(Path fromDir, Path toDir) throws Exception {
        if (fromDir == null || toDir == null) return;
        if (!Files.exists(fromDir)) return;

        if (!Files.exists(toDir)) {
            Files.createDirectories(toDir);
        }

        // 合并移动：保留 toDir 已有内容（尽量不覆盖用户产生的数据），缺失则从 fromDir 补齐。
        String[] importantNames = new String[] { "plugin.jar", "plugin.json", "config.json" };
        for (String name : importantNames) {
            Path src = fromDir.resolve(name);
            Path dst = toDir.resolve(name);
            if (!Files.exists(src)) continue;

            if (!Files.exists(dst)) {
                Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
            } else {
                // 目标已存在：旧文件仅用于兼容残留，直接尝试删除，避免下次又被扫描到。
                try {
                    Files.deleteIfExists(src);
                } catch (Exception ignored) {
                }
            }
        }

        // data 目录：如果目标不存在则整体移动；若已存在则逐文件合并。
        Path srcData = fromDir.resolve("data");
        Path dstData = toDir.resolve("data");
        if (Files.exists(srcData) && Files.isDirectory(srcData)) {
            if (!Files.exists(dstData)) {
                Files.move(srcData, dstData, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.walk(srcData).forEach(p -> {
                    try {
                        Path rel = srcData.relativize(p);
                        Path dst = dstData.resolve(rel);
                        if (Files.isDirectory(p)) {
                            if (!Files.exists(dst)) Files.createDirectories(dst);
                        } else {
                            if (!Files.exists(dst.getParent())) Files.createDirectories(dst.getParent());
                            if (!Files.exists(dst)) {
                                Files.move(p, dst, StandardCopyOption.REPLACE_EXISTING);
                            }
                        }
                    } catch (Exception ignored) {
                    }
                });
            }
        }

        // 若 fromDir 还有残留（比如旧版本产生的其它文件），也一并合并（同名不覆盖）。
        Files.list(fromDir).forEach(p -> {
            try {
                Path dst = toDir.resolve(p.getFileName());
                if (Files.exists(dst)) return;
                Files.move(p, dst, StandardCopyOption.REPLACE_EXISTING);
            } catch (Exception ignored) {
            }
        });

        // 删除旧目录
        deleteRecursively(fromDir);
    }

    // 文件：`src/main/java/fun/vignachu/pet/service/PluginManager.java`
    public void togglePlugin(PluginWrapper wrapper, boolean enable) {
        synchronized (lifecycleLock) {
            if (isDebugPluginsEnabled() && wrapper != null) {
                debugPluginsLog("[PluginManager] toggle request: " + wrapper.getId() + " -> " + (enable ? "on" : "off"));
                debugPluginsLog("[PluginManager] beforeToggle=" + snapshotLoadedPlugins().stream()
                        .map(w -> w.getId() + ":" + (w.isEnabled() ? "on" : "off"))
                        .toList());
            }
            togglePluginInternal(wrapper, enable, new HashSet<>());

            if (isDebugPluginsEnabled() && wrapper != null) {
                debugPluginsLog("[PluginManager] afterToggle=" + snapshotLoadedPlugins().stream()
                        .map(w -> w.getId() + ":" + (w.isEnabled() ? "on" : "off"))
                        .toList());
            }
            
            // 注意：不需要手动 setAll，因为 enabled 是 BooleanProperty，变化会自动触发 ListView 刷新
        }
    }

    private void togglePluginInternal(PluginWrapper wrapper, boolean enable, Set<String> visiting) {
        if (wrapper == null) return;
        
        // 注意：这里不能简单地 if (wrapper.isEnabled() == enable) return;
        // 因为可能出现状态不一致的情况，必须允许"重新启用"以清理状态

        if (context == null) {
            throw new IllegalStateException("PetContext 未初始化，请先调用 setContext(...)");
        }

        String id = wrapper.getId();
        if (id != null && visiting.contains(id)) {
            throw new IllegalStateException("检测到循环依赖: " + id);
        }
        if (id != null) visiting.add(id);

        HostPetContext host = (context instanceof HostPetContext) ? (HostPetContext) context : null;

        if (enable) {
            // ✅ 先检查依赖，确保在任何状态修改之前就失败
            ensureDependenciesEnabled(wrapper, visiting);
            
            // 如果已经启用，先禁用再重新启用（清理状态）
            if (wrapper.isEnabled()) {
                System.out.println("警告：插件已启用，先禁用再重新启用: " + wrapper.getId());
                togglePluginInternal(wrapper, false, visiting);
            }
        } else {
            // 如果已经禁用，直接返回
            if (!wrapper.isEnabled()) {
                if (isDebugPluginsEnabled()) {
                    debugPluginsLog("[PluginManager] 插件已禁用，跳过: " + wrapper.getId());
                }
                return;
            }
            
            // 禁用时：先禁用依赖它的插件（反向依赖）
            for (PluginWrapper dependent : findDependentsOf(wrapper.getId())) {
                if (dependent.isEnabled()) {
                    togglePluginInternal(dependent, false, visiting);
                }
            }
        }

        if (enable) {
            System.out.println("启用插件: " + wrapper.getId());

            // 防御：避免重复启用导致 UI 叠加
            if (host != null) {
                removeContributions(host, wrapper);
            }
            wrapper.clearContributions();

            PetContext pluginContext = (host != null) ? new ScopedPetContext(host, wrapper) : context;
            try {
                runOnFxAndWait(() -> wrapper.getPlugin().onEnable(pluginContext));
                runOnFxAndWait(() -> wrapper.setEnabled(true));
            } catch (Exception e) {
                // 启用失败：必须回滚已注入的 UI/服务（尽力调用 onDisable）并把异常抛出去给 UI。
                try {
                    runOnFxAndWait(() -> wrapper.getPlugin().onDisable(pluginContext));
                } catch (Exception ignored) {
                }
                if (host != null) {
                    removeContributions(host, wrapper);
                }
                wrapper.clearContributions();
                runOnFxAndWait(() -> wrapper.setEnabled(false));
                throw new IllegalStateException("启用插件失败: " + wrapper.getName() + " (" + wrapper.getId() + ")\n" + e.getMessage(), e);
            }
        } else {
            System.out.println("禁用插件: " + wrapper.getId());

            // 关键修复：先清理 UI 注入，再调用 onDisable
            // 这样即使 onDisable 抛异常，UI 也能被清理
            if (host != null) {
                removeContributions(host, wrapper);
            }

            // 传入同样的 scoped context，确保插件 onDisable 也能拿到其 dataFolder、当前桌宠等。
            PetContext pluginContext = (host != null) ? new ScopedPetContext(host, wrapper) : context;
            Exception disableError = null;
            try {
                runOnFxAndWait(() -> wrapper.getPlugin().onDisable(pluginContext));
            } catch (Exception e) {
                disableError = e;
                System.err.println("⚠️ 插件 onDisable 失败: " + wrapper.getId() + " -> " + e.getMessage());
            }

            // 清理记录（即使 onDisable 失败也要清理）
            wrapper.clearContributions();
            runOnFxAndWait(() -> wrapper.setEnabled(false));

            if (disableError != null) {
                throw new IllegalStateException("禁用插件失败: " + wrapper.getName() + " (" + wrapper.getId() + ")\n" + disableError.getMessage(), disableError);
            }
        }

        if (id != null) visiting.remove(id);
    }

    private void ensureDependenciesEnabled(PluginWrapper wrapper, Set<String> visiting) {
        PluginManifest manifest = wrapper.getManifest();
        if (manifest == null || manifest.dependsOn == null || manifest.dependsOn.isEmpty()) return;

        List<String> missing = new ArrayList<>();
        for (String depIdRaw : manifest.dependsOn) {
            String depId = normalizePluginId(depIdRaw);
            if (depId.isBlank()) continue;
            PluginWrapper dep = findById(depId);
            if (dep == null) {
                missing.add(depId);
                if (isDebugPluginsEnabled()) {
                    debugPluginsLog("[PluginManager] 依赖未找到: " + wrapper.getId() + " -> " + depId);
                }
                continue;
            }
            if (!dep.isEnabled()) {
                try {
                    if (isDebugPluginsEnabled()) {
                        debugPluginsLog("[PluginManager] 自动启用依赖: " + wrapper.getId() + " -> " + depId);
                    }
                    togglePluginInternal(dep, true, visiting);
                } catch (Exception e) {
                    missing.add(depId);
                    if (isDebugPluginsEnabled()) {
                        debugPluginsLog("[PluginManager] 依赖启用失败: " + depId + " -> " + e.getMessage());
                    }
                }
            }
        }

        if (!missing.isEmpty()) {
            throw new IllegalStateException("依赖未满足: " + String.join(", ", missing));
        }
    }

    private boolean isDependencyEnabled(String depId) {
        String target = normalizePluginId(depId);
        if (target.isBlank()) return false;
        for (PluginWrapper w : snapshotLoadedPlugins()) {
            String wid = normalizePluginId(w.getId());
            if (target.equals(wid) && w.isEnabled()) {
                return true;
            }
        }
        return false;
    }

    private PluginWrapper findById(String id) {
        if (id == null) return null;
        String target = normalizePluginId(id);
        if (target.isBlank()) return null;
        for (PluginWrapper w : snapshotLoadedPlugins()) {
            String wid = normalizePluginId(w.getId());
            if (target.equals(wid)) return w;
        }
        return null;
    }

    private List<PluginWrapper> findDependentsOf(String pluginId) {
        List<PluginWrapper> out = new ArrayList<>();
        String target = normalizePluginId(pluginId);
        if (target.isBlank()) return out;
        for (PluginWrapper w : snapshotLoadedPlugins()) {
            PluginManifest m = w.getManifest();
            if (m == null || m.dependsOn == null) continue;
            for (String dep : m.dependsOn) {
                String depId = normalizePluginId(dep);
                if (target.equals(depId)) {
                    out.add(w);
                    break;
                }
            }
        }
        return out;
    }

    /**
     * 查询“依赖于某插件”的其它插件（反向依赖）。
     * 用于 UI 提示：禁用某插件时，哪些插件会被联动禁用。
     */
    public List<PluginWrapper> getDependentsOf(String pluginId) {
        return findDependentsOf(pluginId);
    }

    private void enableDefaultPluginsInOrder() {
        boolean progressed;
        int guard = 0;
        do {
            progressed = false;
            for (PluginWrapper w : snapshotLoadedPlugins()) {
                if (w.isEnabled()) continue;
                PluginManifest m = w.getManifest();
                boolean enabledByDefault = (m == null || m.enabledByDefault == null) ? true : Boolean.TRUE.equals(m.enabledByDefault);
                if (!enabledByDefault) continue;
                try {
                    ensureDependenciesEnabled(w, new HashSet<>());
                    togglePlugin(w, true);
                    progressed = true;
                } catch (Exception e) {
                    // 默认启用失败不应中断启动，但需要留痕，避免出现“看起来勾选了但其实没启用/半启用残留”的错觉。
                    System.err.println("⚠️ 默认启用失败: " + w.getName() + " (" + w.getId() + ") -> " + e.getMessage());
                }
            }
            guard++;
        } while (progressed && guard < 50);
    }

    private void migrateLegacyLooseJars(File pluginsDir) {
        File[] files = pluginsDir.listFiles(File::isFile);
        if (files == null) return;
        for (File f : files) {
            String name = f.getName().toLowerCase();
            if (!name.endsWith(".jar")) continue;
            try {
                importPluginJar(f);
                Files.deleteIfExists(f.toPath());
                System.out.println("✅ 已迁移旧格式插件文件到插件目录: " + f.getName());
            } catch (Exception e) {
                System.out.println("❌ 迁移插件失败: " + f.getName() + " -> " + e.getMessage());
            }
        }
    }

    private PluginManifest readManifest(File file) {
        try {
            if (file == null || !file.exists()) return null;
            return MAPPER.readValue(file, PluginManifest.class);
        } catch (Exception e) {
            return null;
        }
    }

    private void writeManifest(File file, PluginManifest manifest) {
        try {
            if (file == null || manifest == null) return;
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(file, manifest);
        } catch (Exception ignored) {
        }
    }

    private static String safe(String s) {
        return (s == null) ? "" : s.trim();
    }

    private static String normalizePluginId(String id) {
        String v = safe(id);
        if (v.isBlank()) return "";
        if ("fun.vignachu.pet.plugin.WorkPlugin".equals(v)) return "fun.vignachu.plugin.work";
        return v.toLowerCase(Locale.ROOT);
    }

    private static void normalizeDependsOn(List<String> dependsOn, String selfId) {
        if (dependsOn == null) return;
        String self = normalizePluginId(selfId);
        List<String> normalized = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String dep : dependsOn) {
            String v = normalizePluginId(dep);
            if (v.isBlank()) continue;
            if (!self.isBlank() && self.equals(v)) continue;
            if (seen.add(v)) normalized.add(v);
        }
        dependsOn.clear();
        dependsOn.addAll(normalized);
    }

    private static void applyBuiltinDependencyDefaults(PluginManifest manifest, String pluginId) {
        if (manifest == null) return;
        String id = normalizePluginId(pluginId);
        if (id.isBlank()) return;

        if ("fun.vignachu.plugin.work".equals(id)) {
            manifest.dependsOn = new ArrayList<>(List.of("fun.vignachu.plugin.shop"));
        } else if ("fun.vignachu.plugin.eatfile".equals(id)) {
            manifest.dependsOn = new ArrayList<>(List.of("fun.vignachu.plugin.work"));
        }
    }

    private static String safeCanonicalPath(File dir) {
        if (dir == null) return "";
        try {
            return dir.getCanonicalPath();
        } catch (Exception e) {
            return dir.getAbsolutePath();
        }
    }

    private static String stripJarExtension(String fileName) {
        if (fileName == null) return "";
        String n = fileName;
        if (n.toLowerCase().endsWith(".jar")) n = n.substring(0, n.length() - 4);
        return n;
    }

    private PluginInfo inspectJar(File jarFile) {
        URLClassLoader cl = null;
        try {
            URL[] urls = { jarFile.toURI().toURL() };
            cl = new ChildFirstURLClassLoader(urls, getClass().getClassLoader());
            List<String> providers = readServiceProviderClassNames(cl);
            for (String className : providers) {
                try {
                    Class<?> cls = Class.forName(className, true, cl);
                    if (!PetPlugin.class.isAssignableFrom(cls)) continue;
                    PetPlugin plugin = (PetPlugin) cls.getDeclaredConstructor().newInstance();
                    PluginInfo info = new PluginInfo();
                    info.id = safe(plugin.getId());
                    info.name = safe(plugin.getName());
                    return info;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (cl != null) closeQuietly(cl);
        }
        return null;
    }

    private static final class PluginInfo {
        String id;
        String name;
    }

    private void deleteRecursively(Path path) throws Exception {
        if (path == null || !Files.exists(path)) return;
        Files.walk(path)
                .sorted(Comparator.reverseOrder())
                .forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (Exception ignored) {
                    }
                });
    }

    private void decrementAndMaybeCloseJarLoader(File jarFile) {
        if (jarFile == null) return;
        Integer count = jarRefCounts.get(jarFile);
        if (count == null) {
            URLClassLoader ucl = jarClassLoaders.remove(jarFile);
            if (ucl != null) closeQuietly(ucl);
            return;
        }

        int next = count - 1;
        if (next <= 0) {
            jarRefCounts.remove(jarFile);
            URLClassLoader ucl = jarClassLoaders.remove(jarFile);
            if (ucl != null) closeQuietly(ucl);
        } else {
            jarRefCounts.put(jarFile, next);
        }
    }

    private void closeQuietly(URLClassLoader cl) {
        if (cl == null) return;
        try {
            cl.close();
        } catch (IOException ignored) {
        }
    }

    private List<String> readServiceProviderClassNames(ClassLoader cl) {
        List<String> list = new ArrayList<>();
        if (cl == null) return list;
        try (var is = cl.getResourceAsStream("META-INF/services/" + PetPlugin.class.getName())) {
            if (is == null) return list;
            try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(is, java.nio.charset.StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String v = line.trim();
                    if (v.isEmpty() || v.startsWith("#")) continue;
                    list.add(v);
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    /**
     * 子优先 classloader：优先从插件 jar 找类，找不到再委托给宿主。
     * 对 JDK/JavaFX/宿主 API 包名走 parent-first，避免破坏核心类型一致性。
     */
    private static final class ChildFirstURLClassLoader extends URLClassLoader {
        ChildFirstURLClassLoader(URL[] urls, ClassLoader parent) {
            super(urls, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded != null) {
                    if (resolve) resolveClass(loaded);
                    return loaded;
                }

                boolean parentFirst = isParentFirst(name);
                
                // 调试日志
                if (name.contains("logging")) {
                    System.out.println("[ChildFirstURLClassLoader] 尝试加载: " + name + ", parentFirst=" + parentFirst);
                }

                if (parentFirst) {
                    // 对JDK/JavaFX核心类，直接委托给父类加载器（标准双亲委派）
                    try {
                        Class<?> fromParent = getParent().loadClass(name);
                        if (resolve) resolveClass(fromParent);
                        if (name.contains("logging")) {
                            System.out.println("[ChildFirstURLClassLoader] ✓ 从父加载器加载成功: " + name);
                        }
                        return fromParent;
                    } catch (ClassNotFoundException e) {
                        if (name.contains("logging")) {
                            System.err.println("[ChildFirstURLClassLoader] ❌ 父类加载器找不到: " + name);
                        }
                        throw e;
                    }
                } else {
                    // 对插件自己的类，优先从插件jar查找（child-first）
                    try {
                        Class<?> found = findClass(name);
                        if (resolve) resolveClass(found);
                        return found;
                    } catch (ClassNotFoundException ignored) {
                        // fallthrough - 插件jar没找到，再委托给父加载器
                    }
                    
                    // 插件jar没找到，尝试父加载器
                    try {
                        Class<?> fromParent = getParent().loadClass(name);
                        if (resolve) resolveClass(fromParent);
                        return fromParent;
                    } catch (ClassNotFoundException e) {
                        throw e;
                    }
                }
            }
        }

        private boolean isParentFirst(String name) {
            if (name.startsWith("fun.vignachu.pet.plugin.")) {
                return false;
            }
            return name.startsWith("java.")
                    || name.startsWith("javax.")
                    || name.startsWith("jdk.")
                    || name.startsWith("sun.")
                    || name.startsWith("com.sun.")
                    || name.startsWith("javafx.")
                    || name.startsWith("org.w3c.")
                    || name.startsWith("org.xml.")
                    || name.startsWith("fun.vignachu.pet.");
        }
    }

    private void removeContributions(HostPetContext host, PluginWrapper wrapper) {
        // 先移除 Tab
        for (var tab : wrapper.getDashboardTabs()) {
            host.removeDashboardTabHandle(tab);
        }

        // 再移除状态行
        for (var row : wrapper.getStatusRows()) {
            host.removeStatusItemHandle(row);
        }

        // 最后移除菜单项
        for (var item : wrapper.getMenuItems()) {
            host.removeMenuItemHandle(item);
        }

        // 移除文件拖拽处理器
        for (var handle : wrapper.getFileDropHandlers()) {
            host.removeFileDropHandler(handle);
        }

        // 强制清理服务注册（防止插件onDisable失败或忘记unregister导致服务残留）
        for (var reg : wrapper.getServiceRegistrations()) {
            try {
                // 使用原始类型，绕过泛型类型检查
                @SuppressWarnings({"unchecked", "rawtypes"})
                Class rawType = reg.type;
                host.unregisterService(rawType, reg.impl);
            } catch (Exception ignored) {
                // 忽略清理失败，确保其他资源能继续清理
            }
        }
    }

}