package fun.vignachu.pet.service;

import java.io.File;
import java.util.List;
import java.util.function.Consumer;

import fun.vignachu.pet.api.PetContext;
import fun.vignachu.pet.model.PluginWrapper;
import javafx.scene.Node;

/**
 * 每个插件启用时使用的 PetContext 包装：记录该插件注入的 UI 句柄，方便禁用时回滚。
 */
public final class ScopedPetContext implements PetContext {
    private final HostPetContext host;
    private final PluginWrapper owner;

    public ScopedPetContext(HostPetContext host, PluginWrapper owner) {
        this.host = host;
        this.owner = owner;
    }

    @Override
    public void say(String text) {
        host.say(text);
    }

    @Override
    public void addDashboardTab(String title, Node content) {
        var tab = host.addDashboardTabHandle(title, content);
        owner.addDashboardTab(tab);
    }

    @Override
    public void addStatusItem(String labelName, Node statusNode) {
        var row = host.addStatusItemHandle(labelName, statusNode);
        owner.addStatusRow(row);
    }

    @Override
    public void addMenuItem(String title, Runnable action) {
        var item = host.addMenuItemHandle(title, action);
        owner.addMenuItem(item);
    }

    @Override
    public java.io.File getDataFolder() {
        var dir = fun.vignachu.pet.util.AppPaths.getPluginDataDir(owner.getId());
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    @Override
    public java.io.File getPluginFolder() {
        var dir = fun.vignachu.pet.util.AppPaths.getPluginDir(owner.getId());
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    @Override
    public java.io.File getConfigFile() {
        return fun.vignachu.pet.util.AppPaths.getPluginConfigFile(owner.getId());
    }

    @Override
    public Object addFileDropHandler(Consumer<List<File>> handler) {
        Object handle = host.addFileDropHandler(handler);
        owner.addFileDropHandler(handle);
        return handle;
    }

    @Override
    public void removeFileDropHandler(Object handle) {
        host.removeFileDropHandler(handle);
        if (handle != null) {
            owner.getFileDropHandlers().remove(handle);
        }
    }

    @Override
    public void setMovementLocked(boolean locked) {
        host.setMovementLocked(locked);
    }

    @Override
    public File resolvePluginFolder(String pluginId) {
        return host.resolvePluginFolder(pluginId);
    }

    @Override
    public File resolvePluginDataFolder(String pluginId) {
        return host.resolvePluginDataFolder(pluginId);
    }

    @Override
    public String getCurrentPetName() {
        return host.getCurrentPetName();
    }

    @Override
    public String getCurrentPetId() {
        return host.getCurrentPetId();
    }

    @Override
    public File getSkinsDir() {
        return host.getSkinsDir();
    }

    @Override
    public <T> void registerService(Class<T> type, T impl) {
        host.registerService(type, impl);
        // 记录服务注册，用于禁用时强制清理
        owner.addServiceRegistration(type, impl);
    }

    @Override
    public <T> void unregisterService(Class<T> type, T impl) {
        host.unregisterService(type, impl);
        // 注意：这里不从 owner.serviceRegistrations 中移除
        // 因为禁用时 removeContributions 会统一清理所有记录
        // 如果这里移除，会导致 onDisable 中的 unregister 与 removeContributions 冲突
    }

    @Override
    public <T> List<T> getServices(Class<T> type) {
        return host.getServices(type);
    }
}
