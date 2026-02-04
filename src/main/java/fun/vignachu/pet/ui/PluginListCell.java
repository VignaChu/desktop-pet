package fun.vignachu.pet.ui;

import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import fun.vignachu.pet.model.PluginWrapper;
import fun.vignachu.pet.service.PluginManager;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;

/**
 * 插件列表单元格，用于 PluginListView。
 * <p>
 * 核心要点：避免在事件处理器中使用闭包捕获的旧 item。
 * 必须在事件处理时通过 getItem() 获取当前真实的 item，
 * 以避免 JavaFX ListCell 复用机制导致的"点击 A 操作 B"问题。
 */
public class PluginListCell extends ListCell<PluginWrapper> {

    private final PluginManager pluginManager;
    private final ListView<PluginWrapper> listView;
    private final Consumer<PluginWrapper> openConfigCallback;

    private final HBox container = new HBox();
    private final CheckBox enabledCheckBox = new CheckBox();
    private final Label nameLabel = new Label();
    private final Button configButton = new Button("⚙");

    /** 当前显示的插件 ID，用于校验事件处理时 item 是否一致 */
    private String currentItemId = null;

    private PluginWrapper boundItem = null;
    private final ChangeListener<Boolean> enabledListener = (obs, oldVal, newVal) -> {
        boolean v = Boolean.TRUE.equals(newVal);
        if (Platform.isFxApplicationThread()) {
            enabledCheckBox.setSelected(v);
        } else {
            Platform.runLater(() -> enabledCheckBox.setSelected(v));
        }
    };

    public PluginListCell(PluginManager pm, ListView<PluginWrapper> listView, Consumer<PluginWrapper> openConfigCallback) {
        this.pluginManager = pm;
        this.listView = listView;
        this.openConfigCallback = openConfigCallback;

        setupUI();
        setupEventHandlers();
    }

    private void setupUI() {
        container.setAlignment(Pos.CENTER_LEFT);
        container.setPadding(new Insets(4, 8, 4, 8));
        container.setSpacing(8);

        nameLabel.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(nameLabel, Priority.ALWAYS);

        configButton.setStyle("-fx-font-size: 14px; -fx-padding: 2 6 2 6;");
        configButton.setTooltip(new Tooltip("配置"));

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        container.getChildren().addAll(enabledCheckBox, nameLabel, spacer, configButton);
    }

    private void setupEventHandlers() {
        // 复选框：切换插件启用状态
        enabledCheckBox.setOnAction(e -> {
            PluginWrapper item = getItem();
            if (item == null) return;

            // 校验当前项是否与预期一致
            String itemId = item.getId();
            if (currentItemId == null || !currentItemId.equals(itemId)) {
                System.err.println("[PluginListCell] ID mismatch: expected=" + currentItemId + ", actual=" + itemId);
                // 回滚 checkbox 状态并刷新
                enabledCheckBox.setSelected(item.isEnabled());
                return;
            }

            boolean wantEnable = enabledCheckBox.isSelected();
            System.out.println("[PluginListCell] toggle: " + item.getId() + " -> " + (wantEnable ? "on" : "off"));

            // 禁用时：检查是否有其他插件依赖此插件
            if (!wantEnable) {
                List<PluginWrapper> dependents = pluginManager.getDependentsOf(item.getId());
                List<PluginWrapper> enabledDependents = dependents.stream()
                        .filter(PluginWrapper::isEnabled)
                        .collect(Collectors.toList());

                if (!enabledDependents.isEmpty()) {
                    String names = enabledDependents.stream()
                            .map(PluginWrapper::getName)
                            .collect(Collectors.joining(", "));

                    Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
                    alert.setTitle("禁用确认");
                    alert.setHeaderText("以下插件依赖于当前插件：");
                    alert.setContentText(names + "\n\n禁用后这些插件也会被禁用，是否继续？");
                    var result = alert.showAndWait();
                    if (result.isEmpty() || result.get() != ButtonType.OK) {
                        enabledCheckBox.setSelected(true); // 撤销更改
                        return;
                    }
                }
            }

            try {
                pluginManager.togglePlugin(item, wantEnable);
                // 不需要手动刷新，因为 PluginWrapper.enabled 是 BooleanProperty
                // ListView 会自动监听并更新 UI
            } catch (Exception ex) {
                ex.printStackTrace();
                // ✅ 失败时必须手动回滚 checkbox 状态
                enabledCheckBox.setSelected(item.isEnabled());
                new Alert(Alert.AlertType.ERROR, "操作失败: " + ex.getMessage()).showAndWait();
            }
        });

        // 配置按钮
        configButton.setOnAction(e -> {
            System.out.println("[PluginListCell] ⚙ 配置按钮被点击");
            PluginWrapper item = getItem();
            if (item == null) {
                System.err.println("[PluginListCell] getItem() 返回 null");
                return;
            }

            String itemId = item.getId();
            System.out.println("[PluginListCell] currentItemId=" + currentItemId + ", itemId=" + itemId);
            if (currentItemId == null || !currentItemId.equals(itemId)) {
                System.err.println("[PluginListCell] config button ID mismatch: expected=" + currentItemId + ", actual=" + itemId);
                return;
            }

            System.out.println("[PluginListCell] openConfig: " + item.getId());
            if (openConfigCallback == null) {
                System.err.println("[PluginListCell] openConfigCallback 是 null！");
                return;
            }
            openConfigCallback.accept(item);
        });
    }

    @Override
    protected void updateItem(PluginWrapper item, boolean empty) {
        super.updateItem(item, empty);

        if (empty || item == null) {
            if (boundItem != null) {
                boundItem.enabledProperty().removeListener(enabledListener);
                boundItem = null;
            }
            currentItemId = null;
            setText(null);
            setGraphic(null);
            return;
        }

        if (boundItem != null && boundItem != item) {
            boundItem.enabledProperty().removeListener(enabledListener);
        }
        boundItem = item;
        boundItem.enabledProperty().addListener(enabledListener);

        currentItemId = item.getId();
        nameLabel.setText(item.getName() != null ? item.getName() : item.getId());
        enabledCheckBox.setSelected(item.isEnabled());

        // 配置按钮始终显示，点击后若无配置界面会提示用户
        configButton.setVisible(true);
        configButton.setManaged(true);

        setGraphic(container);
    }
}
