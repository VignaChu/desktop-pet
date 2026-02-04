package fun.vignachu.pet.service;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import fun.vignachu.pet.api.PetContext;
import fun.vignachu.pet.controller.DashboardController;
import fun.vignachu.pet.controller.PetController;
import fun.vignachu.pet.model.AppState;
import fun.vignachu.pet.util.AppPaths;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;

/**
 * 宿主上下文：用于主程序把能力暴露给插件。
 *
 * 额外提供“可移除”的句柄（Tab/状态行/MenuItem），以便插件禁用时回滚 UI 注入。
 */
public final class HostPetContext implements PetContext {
    private final DashboardController dashboardController;
    private final PetController petController;
    private final AppState appState = AppState.getInstance();

    private final Map<Class<?>, CopyOnWriteArrayList<Object>> services = new ConcurrentHashMap<>();

    public HostPetContext(DashboardController dashboardController, PetController petController) {
        this.dashboardController = dashboardController;
        this.petController = petController;
    }

    @Override
    public void say(String text) {
        petController.showBubble(text);
    }

    @Override
    public void addDashboardTab(String title, Node content) {
        addDashboardTabHandle(title, content);
    }

    public Tab addDashboardTabHandle(String title, Node content) {
        Tab tab = new Tab(title, content);
        TabPane tabPane = dashboardController.getMainTabPane();
        Platform.runLater(() -> tabPane.getTabs().add(tab));
        return tab;
    }

    @Override
    public void addStatusItem(String labelName, Node statusNode) {
        addStatusItemHandle(labelName, statusNode);
    }

    public Node addStatusItemHandle(String labelName, Node statusNode) {
        return dashboardController.addStatusItemHandle(labelName, statusNode);
    }

    public void removeStatusItemHandle(Node statusRow) {
        dashboardController.removeStatusItemHandle(statusRow);
    }

    @Override
    public void addMenuItem(String title, Runnable action) {
        addMenuItemHandle(title, action);
    }

    public MenuItem addMenuItemHandle(String title, Runnable action) {
        return petController.addContextMenuItemHandle(title, action);
    }

    public void removeMenuItemHandle(MenuItem item) {
        petController.removeContextMenuItem(item);
    }

    public void removeDashboardTabHandle(Tab tab) {
        Platform.runLater(() -> dashboardController.getMainTabPane().getTabs().remove(tab));
    }

    @Override
    public Object addFileDropHandler(Consumer<List<File>> handler) {
        return petController.addFileDropHandlerHandle(handler);
    }

    @Override
    public void removeFileDropHandler(Object handle) {
        petController.removeFileDropHandlerHandle(handle);
    }

    @Override
    public void setMovementLocked(boolean locked) {
        petController.setMovementLocked(locked);
    }

    @Override
    public File resolvePluginFolder(String pluginId) {
        return AppPaths.getPluginDir(normalizePluginId(pluginId));
    }

    @Override
    public File resolvePluginDataFolder(String pluginId) {
        return AppPaths.getPluginDataDir(normalizePluginId(pluginId));
    }

    /**
     * 规范化插件ID：转小写，处理历史兼容。
     */
    private static String normalizePluginId(String id) {
        if (id == null || id.isBlank()) return "";
        String v = id.trim();
        // 历史兼容：旧 WorkPlugin 的 ID
        if ("fun.vignachu.pet.plugin.WorkPlugin".equals(v)) {
            return "fun.vignachu.plugin.work";
        }
        return v.toLowerCase(java.util.Locale.ROOT);
    }

    @Override
    public File getDataFolder() {
        // 宿主级别：这里不是“某个插件”的 dataFolder。
        // 外部插件启用时会通过 ScopedPetContext 覆盖为 plugins/<pluginId>/data。
        File dir = AppPaths.getPluginsDir();
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    @Override
    public File getPluginFolder() {
        File dir = AppPaths.getPluginsDir();
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    @Override
    public String getCurrentPetName() {
        String name = appState.currentSkinNameProperty().get();
        if (name == null || name.isBlank()) return "default";
        return name;
    }

    @Override
    public String getCurrentPetId() {
        String id = appState.currentSkinFolderProperty().get();
        if (id == null) return "";
        return id;
    }

    @Override
    public File getSkinsDir() {
        return AppPaths.getSkinsDir();
    }

    @Override
    public <T> void registerService(Class<T> type, T impl) {
        if (type == null || impl == null) return;
        services.computeIfAbsent(type, k -> new CopyOnWriteArrayList<>()).add(impl);
    }

    @Override
    public <T> void unregisterService(Class<T> type, T impl) {
        if (type == null || impl == null) return;
        CopyOnWriteArrayList<Object> list = services.get(type);
        if (list == null) return;
        list.remove(impl);
        if (list.isEmpty()) services.remove(type);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> List<T> getServices(Class<T> type) {
        if (type == null) return List.of();
        CopyOnWriteArrayList<Object> list = services.get(type);
        if (list == null || list.isEmpty()) return List.of();
        return (List<T>) Collections.unmodifiableList(list);
    }
}
