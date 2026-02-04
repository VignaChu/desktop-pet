package my.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import fun.vignachu.pet.api.PetContext;
import fun.vignachu.pet.api.PetPlugin;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import org.kordamp.ikonli.javafx.FontIcon;

import java.io.File;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

public final class MyPlugin implements PetPlugin {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    // 建议稳定不变：用于数据目录隔离
    @Override
    public String getId() {
        return "my.plugin.template";
    }

    @Override
    public String getName() {
        return "插件模板示例";
    }

    @Override
    public void onEnable(PetContext context) {
        // 重要：宿主可能在后台线程启用插件。涉及 UI 的操作统一切到 FX 线程。
        Platform.runLater(() -> {
            context.say("模板插件已启用：" + context.getCurrentPetName());

            // 1) 注入状态条（建议：轻量、可实时刷新）
            Label value = new Label("-");
            context.addStatusItem("模板状态", value);
            value.setText("当前桌宠: " + context.getCurrentPetName());

            // 2) 注入一个 Tab（比如商店/仓库/面板）
            VBox root = new VBox(10);
            root.setPadding(new Insets(10));

            Label title = new Label("这是一个插件面板（Tab）");

            Button btnAddMoney = new Button("加 10");
            btnAddMoney.setGraphic(new FontIcon("fas-coins"));

            Button btnReset = new Button("清空当前桌宠数据");
            btnReset.setGraphic(new FontIcon("fas-trash"));

            HBox buttons = new HBox(10, btnAddMoney, btnReset);

            Label lblMoney = new Label("钱包: 0");

            root.getChildren().addAll(title, buttons, lblMoney);

            // dataFolder 是“插件专属目录”，你可以在这里写 JSON / SQLite / 文件等
            File dataDir = context.getDataFolder();
            File dataFile = new File(dataDir, "pets.json");

            btnAddMoney.setOnAction(e -> {
                Map<String, PetStats> all = loadAll(dataFile);
                PetStats stats = all.computeIfAbsent(context.getCurrentPetName(), k -> new PetStats());
                stats.money += 10;
                saveAll(dataFile, all);
                lblMoney.setText("钱包: " + stats.money);
            });

            btnReset.setOnAction(e -> {
                Map<String, PetStats> all = loadAll(dataFile);
                all.remove(context.getCurrentPetName());
                saveAll(dataFile, all);
                lblMoney.setText("钱包: 0");
            });

            // 初始刷新
            PetStats stats = loadAll(dataFile).getOrDefault(context.getCurrentPetName(), new PetStats());
            lblMoney.setText("钱包: " + stats.money);

            context.addDashboardTab("模板插件", root);

            // 3) 注入右键菜单项（动作入口）
            context.addMenuItem("模板：打招呼", () -> context.say("你好，我是模板插件！"));
        });
    }

    @Override
    public void onDisable(PetContext context) {
        // 宿主会自动回滚你注入的 Tab/状态条/菜单项。
        // 你这里主要负责：停线程/停定时器/释放文件句柄/停止后台任务等。
    }

    private Map<String, PetStats> loadAll(File file) {
        try {
            if (!file.getParentFile().exists()) file.getParentFile().mkdirs();
            if (!file.exists()) return new HashMap<>();
            byte[] bytes = Files.readAllBytes(file.toPath());
            if (bytes.length == 0) return new HashMap<>();
            return MAPPER.readValue(bytes, MAPPER.getTypeFactory().constructMapType(HashMap.class, String.class, PetStats.class));
        } catch (Exception e) {
            return new HashMap<>();
        }
    }

    private void saveAll(File file, Map<String, PetStats> all) {
        try {
            if (!file.getParentFile().exists()) file.getParentFile().mkdirs();
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(file, all);
        } catch (Exception ignored) {
        }
    }

    public static final class PetStats {
        public int money;
    }
}
