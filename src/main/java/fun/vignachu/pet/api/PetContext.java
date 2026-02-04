package fun.vignachu.pet.api;

import javafx.scene.Node;
import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

public interface PetContext {
    // 让桌宠说话
    void say(String text);

    // 添加一个新的 Tab 页签 (用于商店、仓库)
    void addDashboardTab(String title, Node content);

    // ✅ 新增：在主页的"详细信息"栏添加一行状态 (例如：饥饿度、存款)
    void addStatusItem(String labelName, Node statusNode);

    // ✅ 新增：向桌宠添加右键菜单项 (例如：开始打工)
    void addMenuItem(String title, Runnable action);

    // ✅ 新增：获取插件专属的数据存储目录 (用于存 money.json 等)
    File getDataFolder();

    /**
     * 插件根目录（用于存放 config.json、plugin.json 等）。
     *
     * 默认实现返回 dataFolder，兼容老宿主/老插件。
     */
    default File getPluginFolder() {
        return getDataFolder();
    }

    /**
     * 插件配置文件路径。
     *
     * 默认实现：<pluginFolder>/config.json
     */
    default File getConfigFile() {
        return new File(getPluginFolder(), "config.json");
    }

    /**
     * 注册“拖拽文件到桌宠”的处理器。
     *
     * 返回的 handle 可用于移除（宿主会在插件禁用时自动回滚）。
     */
    default Object addFileDropHandler(Consumer<List<File>> handler) {
        return null;
    }

    /**
     * 移除文件拖拽处理器。
     */
    default void removeFileDropHandler(Object handle) {
    }

    /**
     * 锁定/解锁桌宠移动（例如“打工中站着不动”）。
     */
    default void setMovementLocked(boolean locked) {
    }

    /**
     * 解析其他插件的根目录（用于“依赖插件”之间的协作/读取数据）。
     */
    default File resolvePluginFolder(String pluginId) {
        return null;
    }

    /**
     * 解析其他插件的数据目录（通常是 plugins/<pluginId>/data）。
     */
    default File resolvePluginDataFolder(String pluginId) {
        return null;
    }

    /**
     * 当前桌宠名称（通常来自 skin.json 的 meta.name）。
     *
     * 默认返回 "default"，以兼容老宿主/老插件。
     */
    default String getCurrentPetName() {
        return "default";
    }

    /**
     * 当前桌宠标识（通常是皮肤文件夹名，如 defo/Akong）。
     *
     * 默认返回空字符串，以兼容老宿主/老插件。
     */
    default String getCurrentPetId() {
        return "";
    }

    /**
     * 皮肤根目录（用于插件读取当前桌宠的展示图/头像）。
     *
     * 默认返回 null，插件需自行兜底。
     */
    default File getSkinsDir() {
        return null;
    }

    // =======================================================
    // Service Registry (跨插件共享能力)
    // =======================================================

    /**
     * 注册一个可被其它插件依赖的服务实现。
     *
     * 宿主会维护一个“按类型聚合”的服务列表，允许同一类型有多个实现。
     */
    default <T> void registerService(Class<T> type, T impl) {
    }

    /**
     * 取消注册服务实现。
     */
    default <T> void unregisterService(Class<T> type, T impl) {
    }

    /**
     * 获取某类型下已注册的全部服务实现（只读视图）。
     */
    default <T> List<T> getServices(Class<T> type) {
        return Collections.emptyList();
    }

    /**
     * 获取某类型下的第一个服务实现（没有则返回 null）。
     */
    default <T> T getService(Class<T> type) {
        List<T> all = getServices(type);
        return (all == null || all.isEmpty()) ? null : all.get(0);
    }
}