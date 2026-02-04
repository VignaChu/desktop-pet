package fun.vignachu.pet.api;

import javafx.scene.Node;

public interface PetPlugin {
    /**
     * 插件稳定标识。
     *
     * 用于数据目录隔离、卸载/清理定位等。建议保持长期不变（不要包含版本号）。
     *
     * 默认返回实现类全限定名，以兼容旧插件。
     */
    default String getId() {
        return getClass().getName();
    }

    String getName();
    void onEnable(PetContext context);

    /**
     * 可选：返回一个用于“插件配置”的 UI 面板。
     *
     * 宿主会在插件管理页提供“配置”按钮，点击后弹窗展示该 Node。
     * 返回 null 表示该插件没有配置界面。
     */
    default Node createConfigPane(PetContext context) {
        return null;
    }

    default void onDisable(PetContext context) {
        // no-op (optional lifecycle hook)
    }
}