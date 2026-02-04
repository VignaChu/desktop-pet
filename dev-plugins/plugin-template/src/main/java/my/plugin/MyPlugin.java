package my.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import fun.vignachu.pet.api.EconomyService;
import fun.vignachu.pet.api.PetContext;
import fun.vignachu.pet.api.PetPlugin;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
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

            EconomyService economy = context.getService(EconomyService.class);

            Button btnAddMoney = new Button("加 10（钱包）");
            btnAddMoney.setGraphic(new FontIcon("fas-coins"));

            Button btnSpendMoney = new Button("扣 10（钱包）");
            btnSpendMoney.setGraphic(new FontIcon("fas-minus-circle"));

            Button btnReset = new Button("清空当前桌宠数据");
            btnReset.setGraphic(new FontIcon("fas-trash"));

            HBox buttons = new HBox(10, btnAddMoney, btnSpendMoney, btnReset);

            Label lblMoney = new Label("钱包: -");
            Label lblHint = new Label();
            lblHint.setStyle("-fx-text-fill: #666;");

            root.getChildren().addAll(title, buttons, lblMoney, lblHint);

            // dataFolder 是“插件专属目录”，你可以在这里写 JSON / SQLite / 文件等
            // 但“钱/余额”属于全局经济能力，推荐通过 EconomyService（由商店插件提供）进行修改。
            File dataDir = context.getDataFolder();
            File dataFile = new File(dataDir, "demo.json");

            final String petKey = normalizePetKey(context.getCurrentPetName());

            if (economy == null) {
                btnAddMoney.setDisable(true);
                btnSpendMoney.setDisable(true);
                lblHint.setText("未检测到钱包服务：请启用『商店』插件（fun.vignachu.plugin.shop）。");
                lblMoney.setText("钱包: (不可用)");
            } else {
                lblHint.setText("提示：这是通过 EconomyService 改钱的示例（商店插件提供钱包底座）。");
                lblMoney.setText("钱包: " + (int) economy.getBalance(petKey));
            }

            btnAddMoney.setOnAction(e -> {
                if (economy == null) return;
                economy.addMoney(petKey, 10, "template:add");
                lblMoney.setText("钱包: " + (int) economy.getBalance(petKey));
            });

            btnSpendMoney.setOnAction(e -> {
                if (economy == null) return;
                boolean ok = economy.spendMoney(petKey, 10, "template:spend");
                if (!ok) {
                    context.say("钱不够！");
                }
                lblMoney.setText("钱包: " + (int) economy.getBalance(petKey));
            });

            btnReset.setOnAction(e -> {
                // 示例：清空模板插件自己的 demo 数据（不影响钱包）
                Map<String, PetStats> all = loadAll(dataFile);
                all.remove(petKey);
                saveAll(dataFile, all);
                context.say("已清空模板插件 demo 数据");
            });

            // 初始刷新
            loadAll(dataFile);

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
        public int demo;
    }

    private static String normalizePetKey(String key) {
        if (key == null) return "default";
        String v = key.trim();
        return v.isBlank() ? "default" : v;
    }
}
