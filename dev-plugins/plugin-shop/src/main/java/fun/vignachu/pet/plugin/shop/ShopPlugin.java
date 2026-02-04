package fun.vignachu.pet.plugin.shop;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import fun.vignachu.pet.api.EconomyService;
import fun.vignachu.pet.api.PetContext;
import fun.vignachu.pet.api.PetPlugin;
import fun.vignachu.pet.api.PurchaseResult;
import fun.vignachu.pet.api.ShopItem;
import fun.vignachu.pet.api.ShopItemProvider;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.Region;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class ShopPlugin implements PetPlugin {
    private static final String ID = "fun.vignachu.plugin.shop";
    private static final String WORK_PLUGIN_ID = "fun.vignachu.plugin.work";
    private static final String BALANCES_FILE = "balances.json";

    private PetContext context;

    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private EconomyService economyService;

    private final ObservableList<ItemEntry> items = FXCollections.observableArrayList();

    private Label balanceLabel;
    private Label hintLabel;
    private ListView<ItemEntry> list;
    private volatile String currencySymbol = "$";

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getName() {
        return "商店";
    }

    @Override
    public void onEnable(PetContext context) {
        this.context = context;

        // 作为“基础钱包/经济服务”提供者，供其它插件依赖。
        economyService = new ShopEconomyService(context);
        context.registerService(EconomyService.class, economyService);

        // 尝试从旧数据迁移（work 插件的 pets.json.money）到商店钱包
        tryMigrateFromWork(context, economyService);

        context.addDashboardTab("商店", buildShopPane());
        context.addMenuItem("打开商店", () -> context.say("在面板里打开『商店』页签即可。"));
    }

    @Override
    public void onDisable(PetContext context) {
        try {
            if (economyService != null) {
                context.unregisterService(EconomyService.class, economyService);
            }
        } catch (Exception ignored) {
        }
        economyService = null;
        this.context = null;
    }

    @Override
    public Node createConfigPane(PetContext ctx) {
        VBox root = new VBox(10);
        root.setPadding(new Insets(12));
        root.getChildren().addAll(
                new Label("商店插件说明"),
                new Label("- 该插件聚合所有 ShopItemProvider 提供的商品"),
                new Label("- 该插件同时提供 EconomyService（钱包/余额/扣费）"),
                new Label("- 其它插件想上架商品：实现 ShopItemProvider 并在 onEnable 时调用 context.registerService(ShopItemProvider.class, provider)")
        );
        return root;
    }

    private Node buildShopPane() {
        VBox root = new VBox(10);
        root.setPadding(new Insets(10));
        root.setStyle("-fx-background-color: #f6f7fb;");

        balanceLabel = new Label("余额: --");
        balanceLabel.setStyle("-fx-text-fill: #222; -fx-font-size: 14px; -fx-font-weight: bold;");

        hintLabel = new Label("\u3000");
        hintLabel.setStyle("-fx-text-fill: #666;");

        Button refresh = new Button("刷新");
        refresh.setOnAction(e -> refreshItemsAndBalance());

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox top = new HBox(10, balanceLabel, spacer, refresh);
        top.setAlignment(Pos.CENTER_LEFT);
        top.setPadding(new Insets(8));
        top.setStyle("-fx-background-color: #ffffff; -fx-background-radius: 10; -fx-border-color: #e7e9f1; -fx-border-radius: 10;");

        list = new ListView<>(items);
        list.setPlaceholder(new Label("暂无可购买商品（需要有插件注册 ShopItemProvider）"));
        list.setStyle("-fx-background-color: transparent;");
        list.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(ItemEntry item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setGraphic(null);
                    return;
                }

                String iconText = (item.item.icon == null || item.item.icon.isBlank()) ? "\uD83D\uDED2" : item.item.icon;
                Label icon = new Label(iconText);
                icon.setMinWidth(28);
                icon.setAlignment(Pos.CENTER);
                icon.setStyle("-fx-font-size: 18px;");

                Label name = new Label(item.item.name);
                name.setStyle("-fx-font-weight: bold; -fx-font-size: 13px; -fx-text-fill: #222;");

                Label desc = new Label(item.item.description == null ? "" : item.item.description);
                desc.setStyle("-fx-text-fill: #666; -fx-font-size: 11px;");

                Label provider = new Label("来源: " + item.item.providerId);
                provider.setStyle("-fx-text-fill: #999; -fx-font-size: 10px;");

                VBox meta = new VBox(2, name, desc, provider);
                meta.setAlignment(Pos.CENTER_LEFT);

                Region grow = new Region();
                HBox.setHgrow(grow, Priority.ALWAYS);

                String priceText = currencySymbol + String.format(Locale.ROOT, "%.0f", item.item.price);
                Label price = new Label(priceText);
                price.setStyle("-fx-font-weight: bold; -fx-text-fill: #111;");

                Button buy = new Button("购买");
                buy.setOnAction(e -> buyItem(item));

                HBox row = new HBox(10, icon, meta, grow, price, buy);
                row.setAlignment(Pos.CENTER_LEFT);
                row.setPadding(new Insets(10));
                row.setStyle("-fx-background-color: #ffffff; -fx-background-radius: 10; -fx-border-color: #e7e9f1; -fx-border-radius: 10;");

                setText(null);
                setGraphic(row);
            }
        });

        root.getChildren().addAll(top, hintLabel, list);
        VBox.setVgrow(list, Priority.ALWAYS);

        // 初次刷新
        Platform.runLater(this::refreshItemsAndBalance);
        return root;
    }

    private void refreshItemsAndBalance() {
        if (context == null) return;

        EconomyService economy = context.getService(EconomyService.class);
        if (economy == null) {
            balanceLabel.setText("余额: (未检测到钱包服务)");
            hintLabel.setText("提示：请启用『商店』插件（它提供钱包服务）。");
            items.setAll();
            return;
        }

        currencySymbol = economy.getCurrencySymbol();

        String petKey = getPetKey(context);
        double bal = economy.getBalance(petKey);
        balanceLabel.setText("余额: " + economy.getCurrencySymbol() + (int) bal + "  (" + petKey + ")");

        List<ShopItemProvider> providers = context.getServices(ShopItemProvider.class);
        List<ItemEntry> next = new ArrayList<>();
        if (providers != null) {
            for (ShopItemProvider p : providers) {
                try {
                    List<ShopItem> its = p.getItems(context, economy);
                    if (its == null) continue;
                    for (ShopItem it : its) {
                        if (it == null) continue;
                        next.add(new ItemEntry(p, it));
                    }
                } catch (Exception ignored) {
                }
            }
        }

        next.sort(Comparator.comparing(a -> a.item.name));
        items.setAll(next);
        hintLabel.setText("共 " + next.size() + " 个商品");
        if (list != null) list.refresh();
    }

    private void buyItem(ItemEntry sel) {
        if (context == null) return;
        if (sel == null) {
            return;
        }

        EconomyService economy = context.getService(EconomyService.class);
        if (economy == null) {
            new Alert(Alert.AlertType.WARNING, "未检测到经济服务，请启用『打工插件』").show();
            return;
        }

        try {
            PurchaseResult r = sel.provider.purchase(sel.item.id, context, economy);
            if (r == null) r = PurchaseResult.fail("购买失败");
            if (r.ok) {
                context.say("购买成功：" + sel.item.name);
            } else {
                context.say("购买失败：" + (r.message == null ? "" : r.message));
            }
        } catch (Exception ex) {
            context.say("购买异常：" + ex.getMessage());
        }

        refreshItemsAndBalance();
    }

    private static String getPetKey(PetContext ctx) {
        String k = ctx.getCurrentPetName();
        if (k == null || k.isBlank()) k = "default";
        return k;
    }

    private static final class ItemEntry {
        final ShopItemProvider provider;
        final ShopItem item;

        ItemEntry(ShopItemProvider provider, ShopItem item) {
            this.provider = provider;
            this.item = item;
        }
    }

    private static final class ShopEconomyService implements EconomyService {
        private final PetContext context;
        private final Object lock = new Object();
        private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

        ShopEconomyService(PetContext context) {
            this.context = context;
        }

        @Override
        public double getBalance(String petKey) {
            String key = normalizeKey(petKey);
            synchronized (lock) {
                Map<String, Double> all = readAll();
                Double v = all.get(key);
                return v == null ? 0.0 : v;
            }
        }

        @Override
        public void addMoney(String petKey, double amount, String reason) {
            if (amount <= 0) return;
            String key = normalizeKey(petKey);
            synchronized (lock) {
                Map<String, Double> all = readAll();
                double cur = all.getOrDefault(key, 0.0);
                all.put(key, cur + amount);
                writeAll(all);
            }
        }

        @Override
        public boolean spendMoney(String petKey, double amount, String reason) {
            if (amount <= 0) return true;
            String key = normalizeKey(petKey);
            synchronized (lock) {
                Map<String, Double> all = readAll();
                double cur = all.getOrDefault(key, 0.0);
                if (cur < amount) return false;
                all.put(key, cur - amount);
                writeAll(all);
                return true;
            }
        }

        @Override
        public String getCurrencySymbol() {
            return "$";
        }

        boolean hasAccount(String petKey) {
            String key = normalizeKey(petKey);
            synchronized (lock) {
                return readAll().containsKey(key);
            }
        }

        private File getFile() {
            File dir = context.getDataFolder();
            if (!dir.exists()) dir.mkdirs();
            return new File(dir, BALANCES_FILE);
        }

        private Map<String, Double> readAll() {
            File f = getFile();
            try {
                if (f.exists()) {
                    Map<String, Double> m = mapper.readValue(f, new TypeReference<Map<String, Double>>() {});
                    return (m == null) ? new LinkedHashMap<>() : new LinkedHashMap<>(m);
                }
            } catch (Exception ignored) {
            }
            return new LinkedHashMap<>();
        }

        private void writeAll(Map<String, Double> all) {
            try {
                mapper.writeValue(getFile(), all == null ? new LinkedHashMap<>() : all);
            } catch (Exception ignored) {
            }
        }

        private static String normalizeKey(String k) {
            if (k == null || k.isBlank()) return "default";
            return k;
        }
    }

    private void tryMigrateFromWork(PetContext ctx, EconomyService economy) {
        try {
            if (!(economy instanceof ShopEconomyService se)) return;

            File workData = ctx.resolvePluginDataFolder(WORK_PLUGIN_ID);
            if (workData == null) return;
            File pets = new File(workData, "pets.json");
            if (!pets.exists()) return;

            Map<String, Map<String, Object>> all = mapper.readValue(
                    pets,
                    new TypeReference<Map<String, Map<String, Object>>>() {}
            );
            if (all == null || all.isEmpty()) return;

            boolean changed = false;
            for (Map.Entry<String, Map<String, Object>> e : all.entrySet()) {
                String petKey = e.getKey();
                if (petKey == null || petKey.isBlank()) continue;
                if (se.hasAccount(petKey)) continue;

                Map<String, Object> stats = e.getValue();
                if (stats == null) continue;
                double money = asDouble(stats.get("money"), 0.0);
                if (money <= 0) continue;

                se.addMoney(petKey, money, "migrate-from-work");
                changed = true;
            }

            if (changed) {
                ctx.say("（已迁移钱包数据到商店：balances.json）");
            }
        } catch (Exception ignored) {
        }
    }

    private static double asDouble(Object v, double def) {
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof String s) {
            try {
                return Double.parseDouble(s.trim());
            } catch (Exception ignored) {
            }
        }
        return def;
    }
}
