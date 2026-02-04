package fun.vignachu.pet.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.core.type.TypeReference;
import fun.vignachu.pet.api.PetContext;
import fun.vignachu.pet.api.PetPlugin;
import fun.vignachu.pet.api.EconomyService;
import fun.vignachu.pet.api.PurchaseResult;
import fun.vignachu.pet.api.ShopItem;
import fun.vignachu.pet.api.ShopItemProvider;
import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.control.Separator;
import javafx.scene.control.Alert;
import javafx.scene.control.Alert.AlertType;
import javafx.scene.layout.VBox;
import javafx.scene.layout.HBox;
import org.kordamp.ikonli.javafx.FontIcon;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.LinkedHashMap;

public class WorkPlugin implements PetPlugin {
    private static final String ID = "fun.vignachu.plugin.work";
    private static final String LEGACY_ID = "fun.vignachu.pet.plugin.WorkPlugin";
    private PetContext context;
    private final ObjectMapper mapper = new ObjectMapper();

    private static final String STORE_FILE = "pets.json";
    private static final String CONFIG_FILE = "config.json";

    private volatile WorkConfig config;

    // 钱包完全由 EconomyService 管理，不再维护本地 money 字段
    private double hunger = 100; // 0-100
    private double fatigue = 0;  // 0-100

    private String activePetKey = "default";

    private boolean isWorking = false;
    private long workStartTime = 0;

    private Label lblStatus;
    private ProgressBar pbHunger;
    private ProgressBar pbFatigue;

    private AnimationTimer timer;

    private ShopItemProvider shopProvider;

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getName() {
        return "打工生活插件";
    }

    @Override
    public Node createConfigPane(PetContext context) {
        WorkConfig cfg = loadConfig(context);

        VBox root = new VBox(10);
        root.setPadding(new Insets(12));

        Label title = new Label("打工生活插件设置");

        Spinner<Double> wagePerSec = new Spinner<>(0.0, 9999.0, cfg.wagePerSec, 1.0);
        wagePerSec.setEditable(true);

        Spinner<Double> hungerDecayWork = new Spinner<>(0.0, 100.0, cfg.hungerDecayWork, 0.05);
        hungerDecayWork.setEditable(true);

        Spinner<Double> fatigueGainWork = new Spinner<>(0.0, 100.0, cfg.fatigueGainWork, 0.05);
        fatigueGainWork.setEditable(true);

        Spinner<Double> hungerDecayIdle = new Spinner<>(0.0, 100.0, cfg.hungerDecayIdle, 0.05);
        hungerDecayIdle.setEditable(true);

        Spinner<Double> fatigueRecoverIdle = new Spinner<>(0.0, 100.0, cfg.fatigueRecoverIdle, 0.05);
        fatigueRecoverIdle.setEditable(true);

        Spinner<Double> minHungerToWork = new Spinner<>(0.0, 100.0, cfg.minHungerToWork, 1.0);
        minHungerToWork.setEditable(true);

        Spinner<Double> maxFatigueToWork = new Spinner<>(0.0, 100.0, cfg.maxFatigueToWork, 1.0);
        maxFatigueToWork.setEditable(true);

        CheckBox lockMovement = new CheckBox("打工时站着不动（锁定移动）");
        lockMovement.setSelected(cfg.lockMovementWhileWorking);

        CheckBox autoWork = new CheckBox("自动打工（累了就休息，恢复后继续）");
        autoWork.setSelected(cfg.autoWorkEnabled);

        CheckBox autoBuyFood = new CheckBox("饿了自动买食物（需要钱包有钱）");
        autoBuyFood.setSelected(cfg.autoBuyFood);

        Spinner<Double> autoHungerLow = new Spinner<>(0.0, 100.0, cfg.autoHungerLow, 1.0);
        autoHungerLow.setEditable(true);

        Spinner<Double> autoHungerTarget = new Spinner<>(0.0, 100.0, cfg.autoHungerTarget, 1.0);
        autoHungerTarget.setEditable(true);

        Spinner<Double> autoFatigueStop = new Spinner<>(0.0, 100.0, cfg.autoFatigueStop, 1.0);
        autoFatigueStop.setEditable(true);

        Spinner<Double> autoFatigueResume = new Spinner<>(0.0, 100.0, cfg.autoFatigueResume, 1.0);
        autoFatigueResume.setEditable(true);

        TextField forceStopText = new TextField(cfg.forceStopText);
        forceStopText.setPromptText("疲劳到顶时说的话");

        Button btnSave = new Button("保存");
        btnSave.setGraphic(new FontIcon("fas-save"));
        btnSave.setTooltip(new Tooltip("保存到插件目录下的 config.json"));

        Button btnReload = new Button("重新加载");
        btnReload.setGraphic(new FontIcon("fas-sync"));

        btnSave.setOnAction(e -> {
            WorkConfig next = new WorkConfig();
            next.wagePerSec = wagePerSec.getValue();
            next.hungerDecayWork = hungerDecayWork.getValue();
            next.fatigueGainWork = fatigueGainWork.getValue();
            next.hungerDecayIdle = hungerDecayIdle.getValue();
            next.fatigueRecoverIdle = fatigueRecoverIdle.getValue();
            next.minHungerToWork = minHungerToWork.getValue();
            next.maxFatigueToWork = maxFatigueToWork.getValue();
            next.lockMovementWhileWorking = lockMovement.isSelected();
            next.autoWorkEnabled = autoWork.isSelected();
            next.autoBuyFood = autoBuyFood.isSelected();
            next.autoHungerLow = autoHungerLow.getValue();
            next.autoHungerTarget = autoHungerTarget.getValue();
            next.autoFatigueStop = autoFatigueStop.getValue();
            next.autoFatigueResume = autoFatigueResume.getValue();
            next.forceStopText = forceStopText.getText();
            if (next.forceStopText == null || next.forceStopText.isBlank()) next.forceStopText = "累瘫了，强制下班！";

            sanitizeAndMigrateConfig(next);

            saveConfig(context, next);
            config = next;

            Alert alert = new Alert(AlertType.INFORMATION);
            alert.setTitle("已保存");
            alert.setHeaderText(null);
            alert.setContentText("已保存到: " + getConfigFile(context).getAbsolutePath());
            alert.showAndWait();
        });

        btnReload.setOnAction(e -> {
            WorkConfig reloaded = loadConfig(context);
            wagePerSec.getValueFactory().setValue(reloaded.wagePerSec);
            hungerDecayWork.getValueFactory().setValue(reloaded.hungerDecayWork);
            fatigueGainWork.getValueFactory().setValue(reloaded.fatigueGainWork);
            hungerDecayIdle.getValueFactory().setValue(reloaded.hungerDecayIdle);
            fatigueRecoverIdle.getValueFactory().setValue(reloaded.fatigueRecoverIdle);
            minHungerToWork.getValueFactory().setValue(reloaded.minHungerToWork);
            maxFatigueToWork.getValueFactory().setValue(reloaded.maxFatigueToWork);
            lockMovement.setSelected(reloaded.lockMovementWhileWorking);
            autoWork.setSelected(reloaded.autoWorkEnabled);
            autoBuyFood.setSelected(reloaded.autoBuyFood);
            autoHungerLow.getValueFactory().setValue(reloaded.autoHungerLow);
            autoHungerTarget.getValueFactory().setValue(reloaded.autoHungerTarget);
            autoFatigueStop.getValueFactory().setValue(reloaded.autoFatigueStop);
            autoFatigueResume.getValueFactory().setValue(reloaded.autoFatigueResume);
            forceStopText.setText(reloaded.forceStopText);
            config = reloaded;
        });

        root.getChildren().addAll(
                title,
                new Separator(),
                new Label("工资（每秒）："), wagePerSec,
                new Label("打工时饱食减少/秒："), hungerDecayWork,
                new Label("打工时疲劳增加/秒："), fatigueGainWork,
                new Separator(),
                new Label("休息时饱食减少/秒："), hungerDecayIdle,
                new Label("休息时疲劳恢复/秒："), fatigueRecoverIdle,
                new Separator(),
                new Label("开工最低饱食："), minHungerToWork,
                new Label("开工最高疲劳："), maxFatigueToWork,
                lockMovement,
            new Separator(),
            new Label("自动模式："),
            autoWork,
            autoBuyFood,
            new Label("饿了阈值（低于则尝试买食物）："), autoHungerLow,
            new Label("买到目标饱食（最多补到）："), autoHungerTarget,
            new Label("疲劳超过则停止打工休息："), autoFatigueStop,
            new Label("疲劳恢复到则继续打工："), autoFatigueResume,
                new Label("疲劳满时台词："), forceStopText,
                new HBox(10, btnSave, btnReload)
        );

        return root;
    }

    @Override
    public void onEnable(PetContext context) {
        this.context = context;
        mapper.enable(SerializationFeature.INDENT_OUTPUT);
        config = loadConfig(context);

        // 检查 EconomyService 是否可用（由商店插件提供）
        // 注意：在插件加载顺序中，依赖的服务可能稍后才注册，这里不强制失败
        EconomyService economy = context.getService(EconomyService.class);
        if (economy == null) {
            System.err.println("[WorkPlugin] 警告：EconomyService 不可用，请确保商店插件已启用");
            // 继续启用，但功能可能受限
        }

        // 默认商店商品（面包/咖啡）由 Shop 插件统一展示，这里只提供商品清单与购买逻辑。
        shopProvider = new WorkDefaultShopProvider();
        context.registerService(ShopItemProvider.class, shopProvider);

        migrateLegacyDataIfNeeded();
        switchToPet(getPetKey());

        pbHunger = new ProgressBar(hunger / 100.0);
        pbHunger.setStyle("-fx-accent: orange;");
        context.addStatusItem("饱食度", pbHunger);

        pbFatigue = new ProgressBar(fatigue / 100.0);
        pbFatigue.setStyle("-fx-accent: red;");
        context.addStatusItem("疲劳值", pbFatigue);

        lblStatus = new Label("存款: $" + (int) currentBalance());
        context.addStatusItem("钱包", lblStatus);

        context.addMenuItem("开始/停止打工", this::toggleWork);
        context.addMenuItem("自动打工: 开/关", this::toggleAutoWork);

        VBox shopBox = new VBox(10);

        Label title = new Label("快捷补给:");

        Button btnBuyFood = new Button("买食物 ($10) - 恢复20饱食");
        btnBuyFood.setGraphic(new FontIcon("fas-utensils"));
        btnBuyFood.setOnAction(e -> buyItem("面包", 10, 20, 0));

        Button btnBuyCoffee = new Button("买咖啡 ($20) - 恢复30疲劳");
        btnBuyCoffee.setGraphic(new FontIcon("fas-coffee"));
        btnBuyCoffee.setOnAction(e -> buyItem("咖啡", 20, 0, -30));

        Button btnRefresh = new Button("刷新当前桌宠数据");
        btnRefresh.setGraphic(new FontIcon("fas-sync"));
        btnRefresh.setOnAction(e -> Platform.runLater(() -> switchToPet(getPetKey())));

        Button btnReset = new Button("清空当前桌宠数据");
        btnReset.setGraphic(new FontIcon("fas-trash"));
        btnReset.setOnAction(e -> {
            resetCurrentPet();
            saveData();
        });

        shopBox.getChildren().addAll(title, btnBuyFood, btnBuyCoffee, btnRefresh, btnReset);
        context.addDashboardTab("打工生活", shopBox);

        timer = new AnimationTimer() {
            long last = 0;

            @Override
            public void handle(long now) {
                if (now - last > 1_000_000_000L) {
                    // 如果用户切换了桌宠（皮肤），自动切换到对应的数据分区
                    String newKey = getPetKey();
                    if (!newKey.equals(activePetKey)) {
                        switchToPet(newKey);
                    }
                    tick();
                    last = now;
                }
            }
        };
        timer.start();
    }

    @Override
    public void onDisable(PetContext context) {
        if (timer != null) {
            timer.stop();
            timer = null;
        }
        saveData();
        isWorking = false;
        try {
            context.setMovementLocked(false);
        } catch (Exception ignored) {
        }

        // 释放服务注册，避免热重载时重复注册
        try {
            if (shopProvider != null) context.unregisterService(ShopItemProvider.class, shopProvider);
        } catch (Exception ignored) {
        }
    }

    /**
     * 获取经济服务，必须可用（插件已在 onEnable 检查）
     * 如果插件未启用，返回 null
     */
    private EconomyService requireEconomy() {
        if (context == null) {
            return null; // 插件未启用
        }
        EconomyService eco = context.getService(EconomyService.class);
        if (eco == null) {
            System.err.println("[WorkPlugin] 警告：EconomyService 不可用");
        }
        return eco;
    }

    private double currentBalance() {
        EconomyService eco = requireEconomy();
        return eco != null ? eco.getBalance(activePetKey) : 0;
    }

    private void toggleAutoWork() {
        if (context == null) return;
        WorkConfig cfg = (config != null) ? config : new WorkConfig();
        cfg.autoWorkEnabled = !cfg.autoWorkEnabled;
        sanitizeAndMigrateConfig(cfg);
        saveConfig(context, cfg);
        config = cfg;
        context.say("自动打工已" + (cfg.autoWorkEnabled ? "开启" : "关闭"));
    }

    private String getPetKey() {
        if (context == null) return "default";
        String key = context.getCurrentPetName();
        if (key == null || key.isBlank()) key = "default";
        return key;
    }

    private static String normalizePetKey(String petKey) {
        if (petKey == null || petKey.isBlank()) return "default";
        return petKey;
    }

    private void switchToPet(String petKey) {
        // 保存当前，再加载目标
        saveData();
        activePetKey = petKey;
        loadData();
        Platform.runLater(() -> {
            try {
                if (lblStatus != null) lblStatus.setText("存款: $" + (int) currentBalance() + (isWorking ? " (打工中...)" : ""));
            } catch (Exception e) {
                if (lblStatus != null) lblStatus.setText("存款: [服务异常]" + (isWorking ? " (打工中...)" : ""));
            }
            if (pbHunger != null) pbHunger.setProgress(hunger / 100.0);
            if (pbFatigue != null) pbFatigue.setProgress(fatigue / 100.0);
        });
    }

    private void resetCurrentPet() {
        EconomyService eco = requireEconomy();
        if (eco != null) {
            double bal = eco.getBalance(activePetKey);
            if (bal > 0) {
                eco.spendMoney(activePetKey, bal, "reset");
            }
        }
        hunger = 100;
        fatigue = 0;
        isWorking = false;
    }

    private void tick() {
        WorkConfig cfg = (config != null) ? config : new WorkConfig();
        if (isWorking) {
            fatigue = Math.min(100, fatigue + cfg.fatigueGainWork);
            hunger = Math.max(0, hunger - cfg.hungerDecayWork);
            if (fatigue >= 100) {
                stopWork(true, cfg.forceStopText);
            }
        } else {
            fatigue = Math.max(0, fatigue - cfg.fatigueRecoverIdle);
            hunger = Math.max(0, hunger - cfg.hungerDecayIdle);
        }

        autoStep(cfg);

        // 更新UI显示（钱包余额实时从 EconomyService 获取）
        Platform.runLater(() -> {
            if (pbHunger != null) pbHunger.setProgress(hunger / 100.0);
            if (pbFatigue != null) pbFatigue.setProgress(fatigue / 100.0);
            if (lblStatus != null) {
                try {
                    lblStatus.setText("存款: $" + (int) currentBalance() + (isWorking ? " (打工中...)" : ""));
                } catch (Exception e) {
                    lblStatus.setText("存款: [服务异常]" + (isWorking ? " (打工中...)" : ""));
                }
            }
        });
    }

    private void toggleWork() {
        WorkConfig cfg = (config != null) ? config : new WorkConfig();
        if (isWorking) {
            stopWork(true, null);
        } else {
            startWork(true, cfg);
        }
    }

    private void startWork(boolean announce, WorkConfig cfg) {
        if (cfg == null) cfg = new WorkConfig();

        // 只用疲劳作为硬门槛：饱食度为 0 时仍允许打工，否则容易出现“没钱买吃的 -> 永远无法恢复”的死局。
        if (fatigue > cfg.maxFatigueToWork) {
            if (announce) context.say("太累了，先休息一下再打工吧！");
            return;
        }

        if (announce && hunger < cfg.minHungerToWork) {
            // 仅提示，不阻止
            context.say("有点饿但还能坚持一下…开始打工！");
        }

        isWorking = true;
        workStartTime = System.currentTimeMillis();
        if (cfg.lockMovementWhileWorking) {
            try {
                context.setMovementLocked(true);
            } catch (Exception ignored) {
            }
        }
        if (announce && hunger >= cfg.minHungerToWork) {
            context.say("打工开始！");
        }
    }

    private void stopWork(boolean announce, String sayOverride) {
        WorkConfig cfg = (config != null) ? config : new WorkConfig();
        double earned = ((System.currentTimeMillis() - workStartTime) / 1000.0) * cfg.wagePerSec;
        EconomyService eco = requireEconomy();
        if (eco != null) {
            eco.addMoney(activePetKey, earned, "work");
        }
        isWorking = false;
        try {
            context.setMovementLocked(false);
        } catch (Exception ignored) {
        }
        if (announce) {
            if (sayOverride != null && !sayOverride.isBlank()) {
                context.say(sayOverride);
            } else {
                context.say("下班！赚了 $" + (int) earned);
            }
        }
        saveData();
    }

    private void autoStep(WorkConfig cfg) {
        if (context == null) return;
        if (cfg == null) cfg = new WorkConfig();
        if (!cfg.autoWorkEnabled) return;

        long now = System.currentTimeMillis();
        if (now - cfg._lastAutoActionAtMs < 1200L) return;

        // 1) 饿了自动买
        if (cfg.autoBuyFood && hunger < cfg.autoHungerLow) {
            boolean boughtAny = false;
            while (hunger < cfg.autoHungerTarget && currentBalance() >= 10) {
                buyItem("面包", 10, 20, 0, false);
                boughtAny = true;
                // buyItem 会更新 hunger/money
            }
            if (boughtAny) {
                cfg._lastAutoActionAtMs = now;
                return;
            }
        }

        // 2) 累了就休息
        if (isWorking && fatigue > cfg.autoFatigueStop) {
            stopWork(false, null);
            cfg._autoPausedForRest = true;
            cfg._lastAutoActionAtMs = now;
            return;
        }

        // 3) 恢复后继续打工
        if (!isWorking && cfg._autoPausedForRest && fatigue <= cfg.autoFatigueResume) {
            startWork(false, cfg);
            cfg._autoPausedForRest = false;
            cfg._lastAutoActionAtMs = now;
        }
    }

    private File getConfigFile(PetContext context) {
        try {
            // 新宿主：<pluginFolder>/config.json；老宿主：dataFolder/config.json
            return context.getConfigFile();
        } catch (Exception ignored) {
            return new File(context.getDataFolder(), CONFIG_FILE);
        }
    }

    private void migrateLegacyDataIfNeeded() {
        try {
            if (context == null) return;

            // 1) 数据文件 pets.json
            File newDataFile = new File(context.getDataFolder(), STORE_FILE);
            if (!newDataFile.exists()) {
                File oldDataDir = context.resolvePluginDataFolder(LEGACY_ID);
                if (oldDataDir != null) {
                    File oldDataFile = new File(oldDataDir, STORE_FILE);
                    if (oldDataFile.exists()) {
                        newDataFile.getParentFile().mkdirs();
                        Files.copy(oldDataFile.toPath(), newDataFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }

            // 2) 配置文件 config.json
            File newConfigFile = getConfigFile(context);
            if (!newConfigFile.exists()) {
                File oldPluginDir = context.resolvePluginFolder(LEGACY_ID);
                if (oldPluginDir != null) {
                    File oldConfigFile = new File(oldPluginDir, CONFIG_FILE);
                    if (oldConfigFile.exists()) {
                        newConfigFile.getParentFile().mkdirs();
                        Files.copy(oldConfigFile.toPath(), newConfigFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private WorkConfig loadConfig(PetContext context) {
        try {
            File file = getConfigFile(context);
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            if (!file.exists()) {
                WorkConfig cfg = new WorkConfig();
                saveConfig(context, cfg);
                return cfg;
            }
            WorkConfig cfg = mapper.readValue(file, WorkConfig.class);
            boolean changed = sanitizeAndMigrateConfig(cfg);
            if (changed) {
                saveConfig(context, cfg);
            }
            return cfg;
        } catch (Exception ignored) {
            return new WorkConfig();
        }
    }

    private boolean sanitizeAndMigrateConfig(WorkConfig cfg) {
        if (cfg == null) return false;
        boolean changed = false;

        // 基础修正
        if (cfg.wagePerSec < 0) { cfg.wagePerSec = 0; changed = true; }
        if (cfg.hungerDecayWork < 0) { cfg.hungerDecayWork = 0; changed = true; }
        if (cfg.hungerDecayIdle < 0) { cfg.hungerDecayIdle = 0; changed = true; }
        if (cfg.fatigueGainWork < 0) { cfg.fatigueGainWork = 0; changed = true; }
        if (cfg.fatigueRecoverIdle < 0) { cfg.fatigueRecoverIdle = 0; changed = true; }
        if (cfg.minHungerToWork < 0) { cfg.minHungerToWork = 0; changed = true; }
        if (cfg.minHungerToWork > 100) { cfg.minHungerToWork = 100; changed = true; }
        if (cfg.maxFatigueToWork < 0) { cfg.maxFatigueToWork = 0; changed = true; }
        if (cfg.maxFatigueToWork > 100) { cfg.maxFatigueToWork = 100; changed = true; }
        if (cfg.forceStopText == null || cfg.forceStopText.isBlank()) {
            cfg.forceStopText = "累瘫了，强制下班！";
            changed = true;
        }

        // 自动模式阈值修正
        if (cfg.autoHungerLow < 0) { cfg.autoHungerLow = 0; changed = true; }
        if (cfg.autoHungerLow > 100) { cfg.autoHungerLow = 100; changed = true; }
        if (cfg.autoHungerTarget < 0) { cfg.autoHungerTarget = 0; changed = true; }
        if (cfg.autoHungerTarget > 100) { cfg.autoHungerTarget = 100; changed = true; }
        if (cfg.autoHungerTarget < cfg.autoHungerLow) { cfg.autoHungerTarget = cfg.autoHungerLow; changed = true; }

        if (cfg.autoFatigueStop < 0) { cfg.autoFatigueStop = 0; changed = true; }
        if (cfg.autoFatigueStop > 100) { cfg.autoFatigueStop = 100; changed = true; }
        if (cfg.autoFatigueResume < 0) { cfg.autoFatigueResume = 0; changed = true; }
        if (cfg.autoFatigueResume > 100) { cfg.autoFatigueResume = 100; changed = true; }
        if (cfg.autoFatigueResume > cfg.autoFatigueStop) { cfg.autoFatigueResume = cfg.autoFatigueStop; changed = true; }

        // 迁移：如果用户一直用“旧默认值”，自动改成更适合桌宠（更慢的衰减/增长、低操作）。
        // 仅在完全匹配旧默认（基本可视为未改动）时触发，避免覆盖用户手调。
        if (nearly(cfg.wagePerSec, 5.0)
                && nearly(cfg.hungerDecayWork, 2.0)
                && nearly(cfg.fatigueGainWork, 5.0)
                && nearly(cfg.hungerDecayIdle, 0.5)
                && nearly(cfg.fatigueRecoverIdle, 2.0)
                && nearly(cfg.minHungerToWork, 20.0)
                && nearly(cfg.maxFatigueToWork, 80.0)
                && cfg.lockMovementWhileWorking) {
            cfg.hungerDecayWork = 0.10;     // 约 6/分钟
            cfg.hungerDecayIdle = 0.02;     // 约 1.2/分钟
            cfg.fatigueGainWork = 0.20;     // 约 12/分钟
            cfg.fatigueRecoverIdle = 0.30;  // 约 18/分钟
            cfg.minHungerToWork = 0.0;      // 不再产生“饿死锁”
            changed = true;
        }

        // 迁移：如果用户仍在使用当前版本的默认疲劳恢复(0.10/秒)，提升到更舒服的 0.30/秒。
        // 仅在“看起来没手动改过”的前提下触发，避免覆盖用户刻意调慢。
        if (nearly(cfg.fatigueRecoverIdle, 0.10)
                && cfg.hungerDecayWork <= 0.11
                && cfg.fatigueGainWork <= 0.21
                && cfg.hungerDecayIdle <= 0.03) {
            cfg.fatigueRecoverIdle = 0.30;
            changed = true;
        }

        return changed;
    }

    private static boolean nearly(double a, double b) {
        return Math.abs(a - b) <= 1e-9;
    }

    private void saveConfig(PetContext context, WorkConfig cfg) {
        try {
            File file = getConfigFile(context);
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            mapper.writerWithDefaultPrettyPrinter().writeValue(file, cfg);
        } catch (Exception ignored) {
        }
    }

    private void buyItem(String name, int cost, int hungerAdd, int fatigueAdd) {
        buyItem(name, cost, hungerAdd, fatigueAdd, true);
    }

    private void buyItem(String name, int cost, int hungerAdd, int fatigueAdd, boolean announce) {
        EconomyService eco = requireEconomy();
        boolean ok = false;
        if (eco != null) {
            ok = eco.spendMoney(activePetKey, cost, "buy:" + name);
        } else if (announce) {
            context.say("钱包服务不可用！");
            return;
        }

        if (ok) {
            hunger = Math.min(100, hunger + hungerAdd);
            fatigue = Math.max(0, fatigue + fatigueAdd);
            if (announce) context.say("购买了 " + name);
            saveData();
        } else {
            if (announce) context.say("钱不够！");
        }
    }

    private void saveData() {
        try {
            if (context == null) return;
            File dir = context.getDataFolder();
            if (!dir.exists()) dir.mkdirs();

            File file = new File(dir, STORE_FILE);
            Map<String, Stats> all = readAll(file);
            // 只保存 hunger 和 fatigue，money 由 EconomyService 统一管理
            all.put(activePetKey, new Stats(hunger, fatigue));
            mapper.writeValue(file, all);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void loadData() {
        try {
            if (context == null) return;
            File file = new File(context.getDataFolder(), STORE_FILE);
            Map<String, Stats> all = readAll(file);
            Stats s = all.get(activePetKey);
            if (s == null) {
                resetCurrentPet();
                return;
            }
            hunger = s.hunger;
            fatigue = s.fatigue;
        } catch (Exception ignored) {
        }
    }

    private Map<String, Stats> readAll(File file) {
        try {
            if (file.exists()) {
                return mapper.readValue(file, new TypeReference<Map<String, Stats>>() {});
            }
        } catch (Exception ignored) {
        }
        return new LinkedHashMap<>();
    }

    public static final class Stats {
        // money 已移除，由 EconomyService 统一管理（存储在 shop 插件的 balances.json）
        public double hunger;
        public double fatigue;

        public Stats() {
        }

        public Stats(double hunger, double fatigue) {
            this.hunger = hunger;
            this.fatigue = fatigue;
        }
    }

    public static final class WorkConfig {
        public double wagePerSec = 5.0;

        // 每秒变化量（tick 一秒一次）。默认调慢，避免“必须一直管”。
        public double hungerDecayWork = 0.10;
        public double fatigueGainWork = 0.20;

        public double hungerDecayIdle = 0.02;
        public double fatigueRecoverIdle = 0.30;

        // 不再用饱食度作为硬门槛（避免死局），仅用于提示。
        public double minHungerToWork = 0.0;
        public double maxFatigueToWork = 80.0;

        public boolean lockMovementWhileWorking = true;
        public String forceStopText = "累瘫了，强制下班！";

        // 自动模式
        public boolean autoWorkEnabled = false;
        public boolean autoBuyFood = true;
        public double autoHungerLow = 15.0;
        public double autoHungerTarget = 60.0;
        public double autoFatigueStop = 85.0;
        public double autoFatigueResume = 40.0;

        // runtime-only
        public transient long _lastAutoActionAtMs = 0;
        public transient boolean _autoPausedForRest = false;

        public WorkConfig() {
        }
    }

    private final class WorkDefaultShopProvider implements ShopItemProvider {
        @Override
        public String getProviderId() {
            return ID;
        }

        @Override
        public List<ShopItem> getItems(PetContext context, EconomyService economy) {
            List<ShopItem> out = new ArrayList<>();
            out.add(new ShopItem(getProviderId(), "bread", "面包", "\uD83C\uDF5E", 10, "恢复 20 饱食"));
            out.add(new ShopItem(getProviderId(), "coffee", "咖啡", "\u2615", 20, "恢复 30 疲劳"));
            return out;
        }

        @Override
        public PurchaseResult purchase(String itemId, PetContext context, EconomyService economy) {
            if (context == null || economy == null) return PurchaseResult.fail("服务不可用");
            String key = normalizePetKey(context.getCurrentPetName());
            String id = itemId == null ? "" : itemId.trim().toLowerCase(Locale.ROOT);

            if ("bread".equals(id)) {
                if (!economy.spendMoney(key, 10, "buy bread")) return PurchaseResult.fail("钱不够");
                applyToPetStats(key, 20, 0);
                return PurchaseResult.ok("已购买面包");
            }
            if ("coffee".equals(id)) {
                if (!economy.spendMoney(key, 20, "buy coffee")) return PurchaseResult.fail("钱不够");
                applyToPetStats(key, 0, -30);
                return PurchaseResult.ok("已购买咖啡");
            }
            return PurchaseResult.fail("未知商品");
        }

        private void applyToPetStats(String petKey, int hungerAdd, int fatigueAdd) {
            if (WorkPlugin.this.context == null) return;
            String key = normalizePetKey(petKey);

            File dir = WorkPlugin.this.context.getDataFolder();
            if (!dir.exists()) dir.mkdirs();
            File file = new File(dir, STORE_FILE);

            Map<String, Stats> all = readAll(file);
            Stats s = all.get(key);
            if (s == null) s = new Stats(100, 0);  // 默认值：hunger=100, fatigue=0
            s.hunger = Math.min(100, s.hunger + hungerAdd);
            s.fatigue = Math.max(0, s.fatigue + fatigueAdd);
            all.put(key, s);

            try {
                mapper.writeValue(file, all);
            } catch (Exception ignored) {
            }

            if (key.equals(activePetKey)) {
                hunger = s.hunger;
                fatigue = s.fatigue;
                Platform.runLater(() -> {
                    if (pbHunger != null) pbHunger.setProgress(hunger / 100.0);
                    if (pbFatigue != null) pbFatigue.setProgress(fatigue / 100.0);
                });
            }
        }
    }
}
