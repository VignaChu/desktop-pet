package fun.vignachu.pet.model;

import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

public class AppState {
    // 单例模式
    private static final AppState INSTANCE = new AppState();

    // 私有构造函数，防止外部 new
    private AppState() {}

    public static AppState getInstance() {
        return INSTANCE;
    }

    // ==========================================
    // 数据属性定义
    // ==========================================

    /**
     * 1. 皮肤的【显示名称】
     * 来源：skin.json 里的 "name" 字段 (例如："默认机器人defo")
     * 用途：绑定到面板上的 Label 显示给用户看
     */
    private final StringProperty currentSkinName = new SimpleStringProperty("加载中...");

    /**
     * 2. 皮肤的【文件夹名称】 (新增关键字段！)
     * 来源：skins 目录下的文件夹名 (例如："defo")
     * 用途：通知 PetController 去哪个文件夹里找图片
     */
    private final StringProperty currentSkinFolder = new SimpleStringProperty("");

    /**
     * 3. 作者
     * 来源：skin.json
     */
    private final StringProperty currentAuthor = new SimpleStringProperty("未知");

    /**
     * 4. 下拉菜单的数据源
     * 存的是扫描到的所有文件夹名
     */
    private final ObservableList<String> installedSkins = FXCollections.observableArrayList();

    // ==========================================
    // Getters (JavaFX Property 风格)
    // ==========================================

    public StringProperty currentSkinNameProperty() {
        return currentSkinName;
    }

    public StringProperty currentSkinFolderProperty() {
        return currentSkinFolder;
    }

    public StringProperty currentAuthorProperty() {
        return currentAuthor;
    }

    public ObservableList<String> getInstalledSkins() {
        return installedSkins;
    }
}