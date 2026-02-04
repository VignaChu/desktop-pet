package fun.vignachu.pet.controller;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import fun.vignachu.pet.model.AppState;
import fun.vignachu.pet.model.PluginWrapper;
import fun.vignachu.pet.model.SkinData;
import fun.vignachu.pet.service.PluginManager;
import fun.vignachu.pet.service.SkinManager;
import fun.vignachu.pet.ui.PluginListCell;
import fun.vignachu.pet.util.AppInfo;
import fun.vignachu.pet.util.AppPaths;
import fun.vignachu.pet.util.ZipUtils;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputDialog;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.DragEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Modality;

public class DashboardController {

    // =======================================================
    // FXML 控件绑定 (必须与 fxml id 一致)
    // =======================================================

    // --- 主页 (Home) ---
    @FXML private TabPane mainTabPane;
    @FXML private Label lblSkinName;
    @FXML private Label lblAuthor;
    @FXML private Label lblDesc;
    @FXML private ImageView imgPreview;
    @FXML private ComboBox<String> comboSkins;
    @FXML private StackPane dropZone;
    @FXML private VBox statusContainer; // 插件注入状态的容器

    // --- 创作工坊 (Editor) ---
    @FXML private Label lblEditingName;
    @FXML private Label lblEditorStatus;
    @FXML private Button btnCreateNew;
    @FXML private Button btnSaveConfig;

    // Editor - 左侧列表
    @FXML private ListView<String> editorActionList;
    @FXML private Button btnAddAction;
    @FXML private Button btnRemoveAction;

    // Editor - 基础信息表单
    @FXML private TextField editMetaName;
    @FXML private TextField editMetaAuthor;
    @FXML private TextField editMetaVersion;
    @FXML private TextArea editMetaDesc;

    // Editor - 动作属性表单
    @FXML private TextField editDesc; // 动作说明
    @FXML private TextField editPrefix;
    @FXML private TextField editSpeed;
    @FXML private TextField editProb;
    @FXML private TextArea editTexts;

    // --- 其他 ---
    @FXML private ListView<PluginWrapper> pluginListView;
    @FXML private Button btnReloadPlugins;
    @FXML private Button btnClearPluginData;
    @FXML private Button btnUninstallPlugin;
    @FXML private Button btnConfigPlugin;
    @FXML private TextArea consoleArea;

    // --- 关于 (About) ---
    @FXML private Label lblAppName;
    @FXML private Label lblAppVersion;
    @FXML private Label lblAppAuthor;
    @FXML private Label lblAppDesc;

    // =======================================================
    // 业务对象
    // =======================================================
    private final AppState appState = AppState.getInstance();
    private final SkinManager skinManager = new SkinManager();

    // 编辑器状态
    private SkinData editingSkinData;       // 当前正在编辑的数据对象
    private String currentEditingFolder;    // 当前编辑的文件夹名
    private String currentEditingActionKey; // 当前选中的动作Key (如 IDLE)

    @FXML
    public void initialize() {
        // 1. 初始化日志重定向 (最先执行)
        redirectSystemOut();

        // 2. 绑定 UI 到 AppState
        lblSkinName.textProperty().bind(appState.currentSkinNameProperty());
        comboSkins.setItems(appState.getInstalledSkins());

        // 3. 监听下拉框切换
        comboSkins.getSelectionModel().selectedItemProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null) handleSkinChange(newVal);
        });

        // 4. 初始化功能模块
        refreshSkinList();
        initDragAndDrop();
        initEditorLogic();
        initPluginManagerTab();
        installPluginDragAndDropOnScene();
        initAboutTab();

        System.out.println("=== 面板初始化完成 ===");
    }

    private void initAboutTab() {
        try {
            if (lblAppName != null) lblAppName.setText(AppInfo.getName());
            if (lblAppVersion != null) lblAppVersion.setText(AppInfo.getVersion());

            String author = AppInfo.getAuthor();
            if (lblAppAuthor != null) lblAppAuthor.setText(author == null || author.isBlank() ? "-" : author);

            String desc = AppInfo.getDescription();
            if (lblAppDesc != null) lblAppDesc.setText(desc == null || desc.isBlank() ? "-" : desc);
        } catch (Exception ignored) {
            if (lblAppVersion != null) lblAppVersion.setText("-");
        }
    }

    private void initPluginManagerTab() {
        if (pluginListView == null) return;

        PluginManager pm = PluginManager.getInstance();
        pluginListView.setItems(pm.getPluginList());

        // 空列表时也允许接收拖拽事件
        pluginListView.setPickOnBounds(true);

        pluginListView.setPlaceholder(new Label("暂无插件。把 .zip 拖进来，或右键导入。"));

        // 使用独立的 PluginListCell 类，解决 ListCell 复用导致的事件错乱问题
        pluginListView.setCellFactory(list -> new PluginListCell(pm, pluginListView, this::openPluginConfig));

        MenuItem importItem = new MenuItem("导入插件 (.zip)");
        importItem.setOnAction(e -> importPluginViaFileChooser());

        MenuItem reloadItem = new MenuItem("重新扫描 plugins 目录");
        reloadItem.setOnAction(e -> reloadPluginsAsync());

        MenuItem clearDataItem = new MenuItem("清空所选插件数据");
        clearDataItem.setOnAction(e -> clearSelectedPluginData());

        MenuItem removeItem = new MenuItem("卸载所选插件（删除文件夹）");
        removeItem.setOnAction(e -> {
            PluginWrapper selected = pluginListView.getSelectionModel().getSelectedItem();
            if (selected == null || selected.getJarFile() == null) return;

            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                    "确定卸载插件？\n将删除目录：\n" + (selected.getPluginDir() == null ? selected.getJarFile().getParent() : selected.getPluginDir().getPath()),
                    ButtonType.OK, ButtonType.CANCEL);
            confirm.showAndWait().ifPresent(btn -> {
                if (btn == ButtonType.OK) {
                    try {
                        PluginManager.getInstance().uninstallPlugin(selected);
                    } catch (Exception ex) {
                        new Alert(Alert.AlertType.ERROR, "删除失败: " + ex.getMessage()).show();
                    }
                    reloadPluginsAsync();
                }
            });
        });

        pluginListView.setContextMenu(new ContextMenu(importItem, reloadItem, clearDataItem, removeItem));

        if (btnReloadPlugins != null) {
            btnReloadPlugins.setOnAction(e -> reloadPluginsAsync());
        }
        if (btnClearPluginData != null) {
            btnClearPluginData.setOnAction(e -> clearSelectedPluginData());
        }
        if (btnUninstallPlugin != null) {
            btnUninstallPlugin.setOnAction(e -> uninstallSelectedPlugin());
        }
        if (btnConfigPlugin != null) {
            btnConfigPlugin.setOnAction(e -> openSelectedPluginConfig());
        }

        // 允许直接拖拽插件包到插件列表
        pluginListView.setOnDragOver(event -> {
            if (!event.getDragboard().hasFiles()) return;
            boolean supported = event.getDragboard().getFiles().stream().anyMatch(f -> {
                String n = f.getName().toLowerCase();
                return n.endsWith(".jar") || n.endsWith(".zip");
            });
            if (supported) {
                event.acceptTransferModes(TransferMode.COPY);
                event.consume();
            }
        });
        pluginListView.setOnDragDropped(event -> {
            boolean completed = false;
            if (event.getDragboard().hasFiles()) {
                List<File> files = event.getDragboard().getFiles();
                boolean supported = files.stream().anyMatch(f -> {
                    String n = f.getName().toLowerCase();
                    return n.endsWith(".jar") || n.endsWith(".zip");
                });
                if (supported) {
                    handleDroppedFiles(files);
                    completed = true;
                } else {
                    new Alert(Alert.AlertType.INFORMATION, "请拖入 .zip 插件包或 .zip 皮肤包。\n插件包无需解压。").show();
                }
            }
            event.setDropCompleted(completed);
            if (completed) event.consume();
        });
    }

    private void installPluginDragAndDropOnScene() {
        if (mainTabPane == null) return;
        mainTabPane.sceneProperty().addListener((obs, oldScene, newScene) -> {
            if (newScene == null) return;
            // 兜底：确保拖拽到任意位置也能识别
            mainTabPane.setOnDragOver(event -> {
                if (!event.getDragboard().hasFiles()) return;
                boolean supported = event.getDragboard().getFiles().stream().anyMatch(f -> {
                    if (f.isDirectory()) return true;
                    String n = f.getName().toLowerCase();
                    return n.endsWith(".jar") || n.endsWith(".zip");
                });
                if (supported) {
                    event.acceptTransferModes(TransferMode.COPY);
                    event.consume();
                }
            });
            mainTabPane.setOnDragDropped(event -> {
                boolean completed = false;
                if (event.getDragboard().hasFiles()) {
                    List<File> files = event.getDragboard().getFiles();
                    boolean supported = files.stream().anyMatch(f -> {
                        String n = f.getName().toLowerCase();
                        return n.endsWith(".jar") || n.endsWith(".zip");
                    });
                    if (supported) {
                        handleDroppedFiles(files);
                        completed = true;
                    }
                }
                event.setDropCompleted(completed);
                if (completed) event.consume();
            });
            newScene.addEventFilter(DragEvent.DRAG_OVER, event -> {
                if (!event.getDragboard().hasFiles()) return;
                boolean supported = event.getDragboard().getFiles().stream().anyMatch(f -> {
                    if (f.isDirectory()) return true;
                    String n = f.getName().toLowerCase();
                    return n.endsWith(".jar") || n.endsWith(".zip");
                });
                if (supported) {
                    event.acceptTransferModes(TransferMode.COPY);
                    event.consume();
                }
            });
            newScene.addEventFilter(DragEvent.DRAG_DROPPED, event -> {
                boolean completed = false;
                if (event.getDragboard().hasFiles()) {
                    List<File> files = event.getDragboard().getFiles();
                    boolean supported = files.stream().anyMatch(f -> {
                        if (f.isDirectory()) return true;
                        String n = f.getName().toLowerCase();
                        return n.endsWith(".jar") || n.endsWith(".zip");
                    });
                    if (supported) {
                        handleDroppedFiles(files);
                        completed = true;
                    } else {
                        new Alert(Alert.AlertType.INFORMATION, "请拖入 .zip 插件包或 .zip 皮肤包。\n插件包无需解压。").show();
                    }
                }
                event.setDropCompleted(completed);
                if (completed) event.consume();
            });
        });
    }

    private void openSelectedPluginConfig() {
        if (pluginListView == null) return;
        PluginWrapper wrapper = pluginListView.getSelectionModel().getSelectedItem();
        if (wrapper == null) {
            new Alert(Alert.AlertType.INFORMATION, "请先在列表中选择一个插件。").show();
            return;
        }
        openPluginConfig(wrapper);
    }

    private void openPluginConfig(PluginWrapper wrapper) {
        if (wrapper == null) return;
        PluginManager pm = PluginManager.getInstance();
        try {
            System.out.println("[DashboardController] 打开插件配置: " + wrapper.getId() + ", enabled=" + wrapper.isEnabled());
            
            System.out.println("[DashboardController] 1. 创建插件上下文...");
            var pluginContext = pm.createPluginContext(wrapper);
            System.out.println("[DashboardController] 2. 调用 createConfigPane...");
            
            Node pane = null;
            try {
                pane = wrapper.getPlugin().createConfigPane(pluginContext);
            } catch (Throwable t) {
                System.err.println("[DashboardController] ❌ createConfigPane 抛出异常:");
                t.printStackTrace();
                throw t;
            }
            
            System.out.println("[DashboardController] 3. createConfigPane 返回: " + (pane == null ? "null" : pane.getClass().getName()));
            
            if (pane == null) {
                new Alert(Alert.AlertType.INFORMATION, "该插件没有配置项。").show();
                return;
            }

            System.out.println("[DashboardController] 4. 创建 ScrollPane...");
            ScrollPane scroll = new ScrollPane(pane);
            scroll.setFitToWidth(true);

            System.out.println("[DashboardController] 5. 创建 Scene 和 Stage...");
            javafx.scene.Scene scene = new javafx.scene.Scene(scroll, 520, 420);
            javafx.stage.Stage dialog = new javafx.stage.Stage();
            dialog.setTitle("插件配置 - " + wrapper.getName());
            dialog.initModality(Modality.APPLICATION_MODAL);
            if (pluginListView != null && pluginListView.getScene() != null) {
                dialog.initOwner(pluginListView.getScene().getWindow());
            }
            dialog.setScene(scene);
            System.out.println("[DashboardController] 6. 调用 dialog.show()...");
            dialog.show();
            System.out.println("[DashboardController] 7. 配置窗口已显示");
        } catch (Throwable ex) {
            System.err.println("[DashboardController] ❌ 打开配置失败:");
            ex.printStackTrace();
            new Alert(Alert.AlertType.ERROR, "打开配置失败: " + ex.getMessage()).show();
        }
    }

    private void clearSelectedPluginData() {
        if (pluginListView == null) return;
        PluginWrapper selected = pluginListView.getSelectionModel().getSelectedItem();
        if (selected == null) return;

        File dataDir = AppPaths.getPluginDataDir(selected.getId());
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                "确定清空该插件的数据？\n" + dataDir.getPath(),
                ButtonType.OK, ButtonType.CANCEL);
        confirm.showAndWait().ifPresent(btn -> {
            if (btn != ButtonType.OK) return;
            try {
                deleteRecursively(dataDir.toPath());
                new Alert(Alert.AlertType.INFORMATION, "已清空插件数据: " + selected.getName()).show();
            } catch (Exception ex) {
                new Alert(Alert.AlertType.ERROR, "清空失败: " + ex.getMessage()).show();
            }
        });
    }

    private void uninstallSelectedPlugin() {
        if (pluginListView == null) return;
        PluginWrapper selected = pluginListView.getSelectionModel().getSelectedItem();
        if (selected == null || selected.getJarFile() == null) return;

        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                "确定卸载插件？\n将删除文件：\n" + selected.getJarFile().getPath(),
                ButtonType.OK, ButtonType.CANCEL);
        confirm.showAndWait().ifPresent(btn -> {
            if (btn != ButtonType.OK) return;
            try {
                PluginManager.getInstance().uninstallPlugin(selected);
                reloadPluginsAsync();
            } catch (Exception ex) {
                new Alert(Alert.AlertType.ERROR, "卸载失败: " + ex.getMessage()).show();
            }
        });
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

    private void importPluginViaFileChooser() {
        if (pluginListView == null || pluginListView.getScene() == null) {
            new Alert(Alert.AlertType.ERROR, "插件列表未初始化，无法导入插件。").show();
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle("选择插件包 (.zip)");
        chooser.getExtensionFilters().addAll(
            new FileChooser.ExtensionFilter("Plugin Zip", "*.zip"),
                new FileChooser.ExtensionFilter("All Files", "*.*")
        );

        File selected = chooser.showOpenDialog(pluginListView.getScene().getWindow());
        if (selected == null) return;
        handleDroppedFiles(List.of(selected));
    }

    private void handlePluginDroppedFiles(List<File> files) {
        boolean importedAny = false;
        boolean sawPluginPackage = false;
        StringBuilder errors = new StringBuilder();
        String lastImportedId = null;
        for (File file : files) {
            System.out.println("[DashboardController] 拖入插件文件: " + file.getAbsolutePath()
                    + " exists=" + file.exists() + " isFile=" + file.isFile());
            String name = file.getName().toLowerCase();
            if (name.endsWith(".zip")) {
                sawPluginPackage = true;
                handleDroppedFiles(List.of(file));
                continue;
            }
            if (!name.endsWith(".jar")) {
                continue;
            }
            sawPluginPackage = true;

            if (!file.exists() || !file.isFile()) {
                String msg = "插件文件不存在或不是文件: " + file.getAbsolutePath();
                System.err.println("[DashboardController] " + msg);
                errors.append(file.getName()).append(": ").append(msg).append("\n");
                continue;
            }

            try {
                String pluginId = PluginManager.getInstance().importPluginJar(file);
                System.out.println("插件包已导入: " + file.getName() + " -> " + pluginId);
                importedAny = true;
                lastImportedId = (pluginId == null || pluginId.isBlank()) ? file.getName() : pluginId;
            } catch (Exception e) {
                e.printStackTrace();
                errors.append(file.getName()).append(": ").append(e.getMessage()).append("\n");
            }
        }

        if (!sawPluginPackage) {
            new Alert(Alert.AlertType.INFORMATION, "未检测到 .zip 插件包。").show();
            return;
        }

        if (errors.length() > 0) {
            new Alert(Alert.AlertType.ERROR, "部分插件导入失败：\n" + errors).show();
        }

        if (importedAny) {
            reloadPluginsAsync();
        } else if (sawPluginPackage) {
            new Alert(Alert.AlertType.WARNING, "检测到插件包，但未成功导入。\n请查看系统日志以获取详细原因。").show();
        }
    }

    private void reloadPluginsAsync() {
        Thread t = new Thread(() -> {
            try {
                System.out.println("[DashboardController] 开始重载插件...");
                PluginManager.getInstance().loadPlugins();
                Platform.runLater(() -> {
                    if (pluginListView != null) {
                        // 重新绑定列表并强制刷新
                        pluginListView.setItems(PluginManager.getInstance().getPluginList());
                        pluginListView.refresh();
                        System.out.println("[DashboardController] 插件列表已刷新，共 " + PluginManager.getInstance().getPluginList().size() + " 个插件");
                    }
                });
            } catch (Exception ex) {
                System.err.println("[DashboardController] 重载插件失败: " + ex.getMessage());
                Platform.runLater(() -> new Alert(Alert.AlertType.ERROR, "重载插件失败: " + ex.getMessage()).show());
            }
        }, "plugin-loader");
        t.setDaemon(true);
        t.start();
    }

    // =======================================================
    // 逻辑：皮肤切换与预览 (Home Tab)
    // =======================================================

    private void refreshSkinList() {
        List<String> realSkins = skinManager.scanAvailableSkins();
        appState.getInstalledSkins().clear();
        appState.getInstalledSkins().addAll(realSkins);

        if (!realSkins.isEmpty()) {
            // 默认优先选择 defo，否则选字典序第一个
            String defaultSkin = null;
            for (String s : realSkins) {
                if ("defo".equalsIgnoreCase(s)) {
                    defaultSkin = s;
                    break;
                }
            }
            if (defaultSkin == null) defaultSkin = realSkins.get(0);

            comboSkins.getSelectionModel().select(defaultSkin);
            handleSkinChange(defaultSkin);
        } else {
            // lblSkinName 的 textProperty 绑定到了 AppState，不能直接 setText
            appState.currentSkinNameProperty().set("未找到皮肤");
            lblAuthor.setText("-");
        }
    }

    private void handleSkinChange(String skinFolderName) {
        SkinData data = skinManager.loadSkinConfig(skinFolderName);

        if (data != null) {
            // 更新主页信息
            appState.currentSkinNameProperty().set(data.getMeta().getOrDefault("name", "未命名"));
            if (lblAuthor != null) lblAuthor.setText(data.getMeta().getOrDefault("author", "未知"));
            if (lblDesc != null) lblDesc.setText(data.getMeta().getOrDefault("description", "暂无描述"));

            // 更新预览图
            updatePreviewImage(skinFolderName);

            // 通知桌宠切换 (更新 AppState)
            appState.currentSkinFolderProperty().set(skinFolderName);

            // 将数据同步到编辑器
            loadDataToEditor(skinFolderName, data);
        }
    }

    private void updatePreviewImage(String folderName) {
        File file = new File(new File(AppPaths.getSkinsDir(), folderName), "preview.png");
        if (file.exists()) {
            try {
                imgPreview.setImage(new Image(file.toURI().toString()));
            } catch (Exception e) {
                System.err.println("预览图加载失败: " + e.getMessage());
            }
        } else {
            imgPreview.setImage(null);
        }
    }

    // =======================================================
    // 逻辑：创作工坊 (Editor Tab)
    // =======================================================

    private void initEditorLogic() {
        // 新建桌宠
        btnCreateNew.setOnAction(e -> createNewSkin());

        // 保存配置
        btnSaveConfig.setOnAction(e -> saveAllConfig());

        // 列表选择动作 -> 填充表单
        editorActionList.getSelectionModel().selectedItemProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null) loadActionToForm(newVal);
        });

        // 添加动作按钮
        btnAddAction.setOnAction(e -> {
            TextInputDialog dialog = new TextInputDialog("NEW_ACTION");
            dialog.setTitle("添加动作");
            dialog.setHeaderText("请输入动作键名 (建议大写，如 SLEEP)");
            dialog.setContentText("Key:");

            dialog.showAndWait().ifPresent(name -> {
                if (editingSkinData != null && !editingSkinData.getActions().containsKey(name)) {
                    // 创建默认动作配置
                    SkinData.ActionConfig newAction = new SkinData.ActionConfig();
                    newAction.setImgPrefix(name.toLowerCase() + "_");
                    newAction.setSpeed(0.2);

                    editingSkinData.getActions().put(name, newAction);

                    refreshEditorList();
                    editorActionList.getSelectionModel().select(name);
                } else {
                    new Alert(Alert.AlertType.WARNING, "动作已存在或未加载皮肤").show();
                }
            });
        });

        // 删除动作按钮
        btnRemoveAction.setOnAction(e -> {
            String selected = editorActionList.getSelectionModel().getSelectedItem();
            if (selected != null && editingSkinData != null) {
                editingSkinData.getActions().remove(selected);
                refreshEditorList();
                // 清空右侧表单
                editPrefix.clear();
                editSpeed.clear();
                editProb.clear();
                editTexts.clear();
                editDesc.clear();
            }
        });
    }

    // --- 新建桌宠逻辑 ---
    private void createNewSkin() {
        TextInputDialog dialog = new TextInputDialog("MyNewPet");
        dialog.setTitle("新建桌宠");
        dialog.setHeaderText("请输入文件夹名称 (英文)");
        dialog.setContentText("Folder Name:");

        Optional<String> result = dialog.showAndWait();
        if (result.isPresent()) {
            String folderName = result.get().trim();
            if (folderName.isEmpty()) return;

            File newDir = new File(AppPaths.getSkinsDir(), folderName);
            if (newDir.exists()) {
                new Alert(Alert.AlertType.ERROR, "该文件夹已存在！").show();
                return;
            }

            // 创建基本结构
            newDir.mkdirs();
            new File(newDir, "img").mkdir();

            // 生成初始数据
            SkinData newData = new SkinData();
            newData.setMeta(new HashMap<>());
            newData.getMeta().put("name", folderName);
            newData.getMeta().put("author", "Me");
            newData.getMeta().put("version", "1.0");
            newData.getMeta().put("description", "这是一个新创建的桌宠。");

            newData.setGlobal(new SkinData.GlobalConfig());
            newData.setActions(new HashMap<>());

            // 默认添加 IDLE
            SkinData.ActionConfig idle = new SkinData.ActionConfig();
            idle.setImgPrefix("idle_");
            idle.setDescription("默认待机动作");
            newData.getActions().put("IDLE", idle);

            // 保存
            skinManager.saveSkinConfig(folderName, newData);

            // 刷新并选中
            refreshSkinList();
            comboSkins.getSelectionModel().select(folderName);

            new Alert(Alert.AlertType.INFORMATION,
                    "创建成功！\n请去 " + new File(newDir, "img").getPath() + " 文件夹放入图片。")
                    .show();
        }
    }

    // --- 编辑器数据加载 ---
    private void loadDataToEditor(String folderName, SkinData data) {
        this.currentEditingFolder = folderName;
        this.editingSkinData = data;

        // 更新顶部标签
        this.lblEditingName.setText(data.getMeta().getOrDefault("name", folderName));

        // 填充 Meta 表单
        editMetaName.setText(data.getMeta().getOrDefault("name", ""));
        editMetaAuthor.setText(data.getMeta().getOrDefault("author", ""));
        editMetaVersion.setText(data.getMeta().getOrDefault("version", ""));
        editMetaDesc.setText(data.getMeta().getOrDefault("description", ""));

        // 刷新动作列表
        refreshEditorList();
    }

    private void refreshEditorList() {
        if (editingSkinData == null) return;
        editorActionList.getItems().clear();
        editorActionList.getItems().addAll(editingSkinData.getActions().keySet());
    }

    // --- 动作表单填充 ---
    private void loadActionToForm(String actionKey) {
        // 在切换前，先保存上一个动作的修改到内存对象 (可选，这里为了简化，只在点保存按钮时统一保存)
        if (currentEditingActionKey != null) {
            updateObjectFromActionForm(currentEditingActionKey);
        }

        this.currentEditingActionKey = actionKey;
        SkinData.ActionConfig action = editingSkinData.getActions().get(actionKey);

        if (action == null) return;

        // 填充字段
        editDesc.setText(action.getDescription() == null ? "" : action.getDescription());
        editPrefix.setText(action.getImgPrefix());
        editSpeed.setText(String.valueOf(action.getSpeed()));

        // 概率 (在 logic 对象里)
        if (action.getLogic() != null) {
            editProb.setText(String.valueOf(action.getLogic().getProbability()));
        } else {
            editProb.setText("1.0");
        }

        // 台词 (List -> String)
        if (action.getTexts() != null) {
            editTexts.setText(String.join("\n", action.getTexts()));
        } else {
            editTexts.clear();
        }
    }

    // --- 表单回写到对象 ---
    private void updateObjectFromActionForm(String actionKey) {
        if (editingSkinData == null) return;
        SkinData.ActionConfig action = editingSkinData.getActions().get(actionKey);
        if (action == null) return;

        action.setDescription(editDesc.getText());
        action.setImgPrefix(editPrefix.getText());

        try {
            action.setSpeed(Double.parseDouble(editSpeed.getText()));
        } catch (Exception e) {} // 忽略格式错误

        try {
            double p = Double.parseDouble(editProb.getText());
            if (action.getLogic() == null) action.setLogic(new SkinData.LogicConfig());
            action.getLogic().setProbability(p);
        } catch (Exception e) {}

        String txt = editTexts.getText();
        if (txt != null && !txt.isBlank()) {
            action.setTexts(List.of(txt.split("\\n")));
        } else {
            action.setTexts(null);
        }
    }

    // --- 保存到磁盘 ---
    private void saveAllConfig() {
        if (editingSkinData == null) return;

        // 1. 保存当前正在编辑的动作表单
        if (currentEditingActionKey != null) {
            updateObjectFromActionForm(currentEditingActionKey);
        }

        // 2. 保存 Meta 信息
        editingSkinData.getMeta().put("name", editMetaName.getText());
        editingSkinData.getMeta().put("author", editMetaAuthor.getText());
        editingSkinData.getMeta().put("version", editMetaVersion.getText());
        editingSkinData.getMeta().put("description", editMetaDesc.getText());

        // 3. 写入文件
        if (currentEditingFolder != null) {
            skinManager.saveSkinConfig(currentEditingFolder, editingSkinData);

            if (lblEditorStatus != null) {
                lblEditorStatus.setText("已保存 " + java.time.LocalTime.now().toString().substring(0, 8));
            }

            // 刷新界面显示（因为名字可能改了）
            handleSkinChange(currentEditingFolder);
        }
    }

    // =======================================================
    // 接口：供插件调用 (PetContext 实现)
    // =======================================================

    public void addStatusItem(String labelName, Node statusNode) {
        addStatusItemHandle(labelName, statusNode);
    }

    /**
     * 添加状态行并返回句柄（用于插件禁用时移除）。
     */
    public Node addStatusItemHandle(String labelName, Node statusNode) {
        HBox row = new HBox(10);
        Label lbl = new Label(labelName + ":");
        lbl.setMinWidth(60);
        lbl.setStyle("-fx-font-weight: bold; -fx-text-fill: #555;");
        row.getChildren().addAll(lbl, statusNode);

        Platform.runLater(() -> statusContainer.getChildren().add(row));
        return row;
    }

    public void removeStatusItemHandle(Node statusRow) {
        if (statusRow == null) return;
        Platform.runLater(() -> statusContainer.getChildren().remove(statusRow));
    }

    public TabPane getMainTabPane() {
        return mainTabPane;
    }

    // =======================================================
    // 杂项：日志与拖拽
    // =======================================================

    private void redirectSystemOut() {
        PrintStream originalOut = System.out;
        OutputStream guiOutputStream = new OutputStream() {
            @Override
            public void write(int b) { updateText(String.valueOf((char) b)); }
            @Override
            public void write(byte[] b, int off, int len) {
                updateText(new String(b, off, len, StandardCharsets.UTF_8));
            }
            private void updateText(String text) {
                Platform.runLater(() -> {
                    if (consoleArea != null) consoleArea.appendText(text);
                });
                try { originalOut.write(text.getBytes(StandardCharsets.UTF_8)); } catch (IOException e) {}
            }
        };
        try {
            PrintStream ps = new PrintStream(guiOutputStream, true, StandardCharsets.UTF_8);
            System.setOut(ps);
            System.setErr(ps);
        } catch (Exception e) {}
    }

    private void initDragAndDrop() {
        if (dropZone == null) return;
        dropZone.setOnDragOver(event -> {
            if (event.getGestureSource() != dropZone && event.getDragboard().hasFiles()) {
                boolean supported = event.getDragboard().getFiles().stream().anyMatch(f -> {
                    String n = f.getName().toLowerCase();
                    return n.endsWith(".jar") || n.endsWith(".zip");
                });
                if (supported) {
                    event.acceptTransferModes(TransferMode.COPY);
                }
                dropZone.setStyle("-fx-border-color: #4CAF50; -fx-border-style: dashed; -fx-background-color: #e8f5e9;");
            }
            event.consume();
        });

        dropZone.setOnDragExited(event -> {
            dropZone.setStyle("-fx-border-color: #aaa; -fx-border-style: dashed; -fx-background-color: #fff;");
            event.consume();
        });

        dropZone.setOnDragDropped(event -> {
            boolean completed = false;
            if (event.getDragboard().hasFiles()) {
                List<File> files = event.getDragboard().getFiles();
                boolean supported = files.stream().anyMatch(f -> {
                    if (f.isDirectory()) return true;
                    String n = f.getName().toLowerCase();
                    return n.endsWith(".jar") || n.endsWith(".zip");
                });
                if (supported) {
                    handleDroppedFiles(files);
                    completed = true;
                }
            }
            dropZone.setStyle("-fx-border-color: #aaa; -fx-border-style: dashed; -fx-background-color: #fff;");
            event.setDropCompleted(completed);
            event.consume();
        });
    }

    private void handleDroppedFiles(List<File> files) {
        System.out.println("[DashboardController] 收到拖拽文件: " + (files == null ? 0 : files.size()));
        for (File file : files) {
            if (file.isDirectory()) {
                File jar = findPluginJarInDir(file);
                if (jar != null) {
                    handlePluginDroppedFiles(List.of(jar));
                } else {
                    new Alert(Alert.AlertType.INFORMATION, "未在文件夹中找到插件包（.zip）：\n" + file.getPath()).show();
                }
                continue;
            }
            String name = file.getName().toLowerCase();
            if (name.endsWith(".zip")) {
                System.out.println("检测到安装包: " + file.getName());
                if (tryInstallPluginZip(file)) {
                    continue;
                }
                try {
                    // zip 默认用于皮肤安装
                    File targetDir = AppPaths.getSkinsDir();
                    ZipUtils.unzip(file, targetDir);

                    Platform.runLater(() -> {
                        Alert alert = new Alert(Alert.AlertType.INFORMATION, "安装/解压成功！\n请刷新或重启程序生效。");
                        alert.show();
                        refreshSkinList();
                    });
                } catch (Exception e) {
                    e.printStackTrace();
                    Platform.runLater(() -> new Alert(Alert.AlertType.ERROR, "安装失败: " + e.getMessage()).show());
                }
            } else if (name.endsWith(".jar")) {
                handlePluginDroppedFiles(List.of(file));
            }
        }
    }

    private File findPluginJarInDir(File dir) {
        if (dir == null || !dir.isDirectory()) return null;
        File direct = new File(dir, "plugin.jar");
        if (direct.exists() && direct.isFile()) return direct;
        File[] jars = dir.listFiles(f -> f.isFile() && f.getName().toLowerCase().endsWith(".jar"));
        if (jars == null || jars.length == 0) return null;
        return jars[0];
    }

    private File findPluginJarInDirRecursive(File dir) {
        if (dir == null || !dir.isDirectory()) return null;
        File direct = new File(dir, "plugin.jar");
        if (direct.exists() && direct.isFile()) return direct;
        File[] children = dir.listFiles();
        if (children == null) return null;
        for (File child : children) {
            if (child.isFile() && child.getName().toLowerCase().endsWith(".jar")) {
                return child;
            }
            if (child.isDirectory()) {
                File found = findPluginJarInDirRecursive(child);
                if (found != null) return found;
            }
        }
        return null;
    }

    private boolean tryInstallPluginZip(File zipFile) {
        if (zipFile == null || !zipFile.exists() || !zipFile.isFile()) return false;
        if (!isPluginZip(zipFile)) return false;

        Path tmpDir = null;
        try {
            tmpDir = Files.createTempDirectory("plugin-zip-");
            ZipUtils.unzip(zipFile, tmpDir.toFile());
            File jar = findPluginJarInDirRecursive(tmpDir.toFile());
            if (jar == null) {
                new Alert(Alert.AlertType.ERROR, "插件包内未找到 plugin.jar：\n" + zipFile.getName()).show();
                return true;
            }
            handlePluginDroppedFiles(List.of(jar));
            return true;
        } catch (Exception e) {
            e.printStackTrace();
            new Alert(Alert.AlertType.ERROR, "插件包安装失败: " + e.getMessage()).show();
            return true;
        } finally {
            try {
                if (tmpDir != null) deleteRecursively(tmpDir);
            } catch (Exception ignored) {
            }
        }
    }

    private boolean isPluginZip(File zipFile) {
        if (zipFile == null || !zipFile.exists()) return false;
        try (ZipFile zip = new ZipFile(zipFile)) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName().toLowerCase();
                if (name.endsWith("plugin.jar") || name.endsWith("plugin.json")) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }
}
