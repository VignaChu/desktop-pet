package fun.vignachu.pet.util;

import java.io.File;
import java.net.URI;

public final class AppPaths {
    private AppPaths() {
    }

    /**
     * 应用根目录（打包后为 DesktopPet/；开发模式下为项目根目录）。
     */
    public static File getAppHomeDir() {
        try {
            URI uri = AppPaths.class.getProtectionDomain().getCodeSource().getLocation().toURI();
            File location = new File(uri);

            // 打包运行：.../DesktopPet/app/desktop-pet-x.y.jar
            if (location.isFile()) {
                File appDir = location.getParentFile();
                if (appDir != null && "app".equalsIgnoreCase(appDir.getName())) {
                    File home = appDir.getParentFile();
                    if (home != null) return home;
                }
                if (appDir != null) return appDir;
            }

            // 开发运行：.../target/classes
            if (location.isDirectory()) {
                if ("classes".equalsIgnoreCase(location.getName())) {
                    File target = location.getParentFile();
                    if (target != null && "target".equalsIgnoreCase(target.getName())) {
                        File home = target.getParentFile();
                        if (home != null) return home;
                    }
                }
                return location;
            }
        } catch (Exception ignored) {
        }

        return new File(System.getProperty("user.dir"));
    }

    /**
     * 皮肤目录（随程序分发，用户可自行添加）。
     */
    public static File getSkinsDir() {
        return new File(getAppHomeDir(), "skins");
    }

    public static File getAppDataDir() {
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.isBlank()) {
            return new File(appData, "DesktopPet");
        }
        return new File(System.getProperty("user.home"), ".desktop-pet");
    }

    public static File getPluginsDir() {
        // 用户要求：插件及其数据与程序同目录（便携包友好，避免落在 C 盘的 AppData）。
        return new File(getAppHomeDir(), "plugins");
    }

    /**
     * 旧版兼容：历史版本把插件放在 %APPDATA%/DesktopPet/plugins。
     * 仅用于启动时迁移，不再作为默认存储位置。
     */
    public static File getLegacyPluginsDir() {
        return new File(getAppDataDir(), "plugins");
    }

    /**
     * 插件根目录：plugins/<pluginId>/
     */
    public static File getPluginDir(String pluginId) {
        String safe = sanitizeFileName(pluginId);
        if (safe.isBlank()) safe = "unknown-plugin";
        return new File(getPluginsDir(), safe);
    }

    /**
     * 插件 jar 固定路径：plugins/<pluginId>/plugin.jar
     */
    public static File getPluginJarFile(String pluginId) {
        return new File(getPluginDir(pluginId), "plugin.jar");
    }

    /**
     * 插件元信息：plugins/<pluginId>/plugin.json
     */
    public static File getPluginManifestFile(String pluginId) {
        return new File(getPluginDir(pluginId), "plugin.json");
    }

    /**
     * 插件配置文件（由插件自行定义结构）：plugins/<pluginId>/config.json
     */
    public static File getPluginConfigFile(String pluginId) {
        return new File(getPluginDir(pluginId), "config.json");
    }

    /**
     * 插件数据目录（插件运行时写入）：plugins/<pluginId>/data/
     */
    public static File getPluginDataDir(String pluginId) {
        return new File(getPluginDir(pluginId), "data");
    }

    private static String sanitizeFileName(String input) {
        if (input == null) return "";
        // Windows 不允许: \ / : * ? " < > |
        return input
                .trim()
                .replaceAll("[\\\\/:*?\"<>|]", "_")
                .replaceAll("\\s+", " ");
    }
}
