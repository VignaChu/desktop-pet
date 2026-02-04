package fun.vignachu.pet.model;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import fun.vignachu.pet.api.PetPlugin;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.Node;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Tab;

public final class PluginWrapper {
    private final PetPlugin plugin;
    private final File jarFile;
    private final File pluginDir;
    private final PluginManifest manifest;
    // 使用 JavaFX Property 使 ListView 能监听状态变化并自动刷新 UI
    private final BooleanProperty enabled = new SimpleBooleanProperty(false);

    // 记录该插件对 UI 的注入，禁用时需要回滚
    private final List<Tab> dashboardTabs = new ArrayList<>();
    private final List<Node> statusRows = new ArrayList<>();
    private final List<MenuItem> menuItems = new ArrayList<>();
    private final List<Object> fileDropHandlers = new ArrayList<>();
    // 记录该插件注册的服务，用于禁用时强制清理
    private final List<ServiceRegistration> serviceRegistrations = new ArrayList<>();

    public PluginWrapper(PetPlugin plugin, File jarFile, File pluginDir, PluginManifest manifest) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.jarFile = jarFile;
        this.pluginDir = pluginDir;
        this.manifest = manifest;
    }

    public PetPlugin getPlugin() {
        return plugin;
    }

    public File getJarFile() {
        return jarFile;
    }

    public File getPluginDir() {
        return pluginDir;
    }

    public PluginManifest getManifest() {
        return manifest;
    }

    public boolean isEnabled() {
        return enabled.get();
    }

    public void setEnabled(boolean enabled) {
        this.enabled.set(enabled);
    }

    public BooleanProperty enabledProperty() {
        return enabled;
    }

    public void addDashboardTab(Tab tab) {
        if (tab != null) dashboardTabs.add(tab);
    }

    public void addStatusRow(Node row) {
        if (row != null) statusRows.add(row);
    }

    public void addMenuItem(MenuItem item) {
        if (item != null) menuItems.add(item);
    }

    public void addFileDropHandler(Object handle) {
        if (handle != null) fileDropHandlers.add(handle);
    }

    public List<Tab> getDashboardTabs() {
        return dashboardTabs;
    }

    public List<Node> getStatusRows() {
        return statusRows;
    }

    public List<MenuItem> getMenuItems() {
        return menuItems;
    }

    public List<Object> getFileDropHandlers() {
        return fileDropHandlers;
    }

    public void addServiceRegistration(Class<?> type, Object impl) {
        if (type != null && impl != null) {
            serviceRegistrations.add(new ServiceRegistration(type, impl));
        }
    }

    public List<ServiceRegistration> getServiceRegistrations() {
        return serviceRegistrations;
    }

    public void clearContributions() {
        dashboardTabs.clear();
        statusRows.clear();
        menuItems.clear();
        fileDropHandlers.clear();
        serviceRegistrations.clear();
    }

    public String getName() {
        // 显示名优先使用 manifest.name，这样用户只改 plugin.json 也能立刻改名。
        if (manifest != null && manifest.name != null && !manifest.name.isBlank()) {
            return manifest.name.trim();
        }

        try {
            return plugin.getName();
        } catch (Exception e) {
            return plugin.getClass().getName();
        }
    }

    /**
     * 用于文件夹/存储的稳定标识。
     */
    public String getId() {
        // 规则：优先使用 plugins/<pluginId>/plugin.json 的 manifest.id，保证数据目录/依赖/卸载一致。
        // 其次才使用插件声明的 getId()，最后兜底 jar 文件名。
        String base = null;

        if (manifest != null && manifest.id != null && !manifest.id.isBlank()) {
            base = manifest.id;
        }

        if (base == null || base.isBlank()) {
            try {
                base = plugin.getId();
            } catch (Exception ignored) {
            }
        }

        if (base == null || base.isBlank()) {
            if (jarFile != null) {
                base = jarFile.getName();
                if (base.toLowerCase().endsWith(".jar")) {
                    base = base.substring(0, base.length() - 4);
                }
            } else {
                base = plugin.getClass().getName();
            }
        }

        return base
                .trim()
                .replaceAll("[\\\\/:*?\"<>|]", "_")
                .replaceAll("\\s+", " ");
    }

    @Override
    public String toString() {
        String jar = (jarFile == null) ? "internal" : jarFile.getName();
        return getName() + " (" + jar + ")" + (enabled.get() ? " [enabled]" : " [disabled]");
    }

    /**
     * 服务注册记录：用于禁用插件时强制清理服务。
     */
    public static final class ServiceRegistration {
        public final Class<?> type;
        public final Object impl;

        public ServiceRegistration(Class<?> type, Object impl) {
            this.type = type;
            this.impl = impl;
        }
    }
}
