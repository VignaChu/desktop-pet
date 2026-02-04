package fun.vignachu.pet.plugin.clipboard;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import fun.vignachu.pet.api.PetContext;
import fun.vignachu.pet.api.PetPlugin;
import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public class ClipboardPlugin implements PetPlugin {
    private static final String ID = "fun.vignachu.plugin.clipboard";
    private static final String STORE_FILE = "clipboard.json";

    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private PetContext context;

    private final ObservableList<ClipItem> items = FXCollections.observableArrayList();
    private final ObservableList<ClipItem> filtered = FXCollections.observableArrayList();

    private AnimationTimer poller;
    private String lastSeen = "";

    private volatile Config config = new Config();

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss", Locale.CHINA)
            .withZone(ZoneId.systemDefault());

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getName() {
        return "剪贴板管家";
    }

    @Override
    public Node createConfigPane(PetContext ctx) {
        Config cfg = loadConfig(ctx);

        VBox root = new VBox(10);
        root.setPadding(new Insets(12));

        CheckBox enabled = new CheckBox("启用剪贴板监听");
        enabled.setSelected(cfg.enabled);

        Spinner<Integer> pollMs = new Spinner<>(150, 5000, cfg.pollIntervalMs, 50);
        pollMs.setEditable(true);

        Spinner<Integer> maxItems = new Spinner<>(10, 2000, cfg.maxItems, 10);
        maxItems.setEditable(true);

        Spinner<Integer> maxChars = new Spinner<>(200, 50000, cfg.maxChars, 200);
        maxChars.setEditable(true);

        Button save = new Button("保存");
        save.setOnAction(e -> {
            Config next = new Config();
            next.enabled = enabled.isSelected();
            next.pollIntervalMs = pollMs.getValue();
            next.maxItems = maxItems.getValue();
            next.maxChars = maxChars.getValue();
            config = next;
            saveConfig(ctx, next);
            restartPolling();
            new Alert(Alert.AlertType.INFORMATION, "已保存到: " + ctx.getConfigFile().getAbsolutePath()).show();
        });

        root.getChildren().addAll(
                new Label("剪贴板管家设置"),
                new Separator(),
                enabled,
                row("轮询间隔(ms)", pollMs),
                row("最大记录条数", maxItems),
                row("单条最大字符", maxChars),
                save
        );

        return root;
    }

    @Override
    public void onEnable(PetContext context) {
        this.context = context;
        this.config = loadConfig(context);
        loadStore();

        context.addDashboardTab("剪贴板", buildDashboard());
        context.addMenuItem("打开剪贴板历史", () -> context.say("剪贴板管家已在控制台的『剪贴板』页签中。"));

        restartPolling();
    }

    @Override
    public void onDisable(PetContext context) {
        stopPolling();
        saveStore();
    }

    private Node buildDashboard() {
        BorderPane root = new BorderPane();
        root.setPadding(new Insets(10));

        TextField search = new TextField();
        search.setPromptText("搜索剪贴板内容...");

        ListView<ClipItem> list = new ListView<>(filtered);
        list.setCellFactory(v -> new ListCell<>() {
            @Override
            protected void updateItem(ClipItem item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    return;
                }
                String pin = item.pinned ? "[★] " : "";
                String preview = item.text == null ? "" : item.text.replaceAll("\\s+", " ").trim();
                if (preview.length() > 80) preview = preview.substring(0, 80) + "...";
                setText(pin + TIME_FMT.format(Instant.ofEpochMilli(item.createdAt)) + "  " + preview);
            }
        });

        TextArea preview = new TextArea();
        preview.setWrapText(true);
        preview.setEditable(false);

        list.getSelectionModel().selectedItemProperty().addListener((obs, ov, nv) -> {
            preview.setText(nv == null ? "" : (nv.text == null ? "" : nv.text));
        });

        Button btnCopyBack = new Button("回填到剪贴板");
        btnCopyBack.setOnAction(e -> {
            ClipItem sel = list.getSelectionModel().getSelectedItem();
            if (sel == null || sel.text == null) return;
            ClipboardContent cc = new ClipboardContent();
            cc.putString(sel.text);
            Clipboard.getSystemClipboard().setContent(cc);
            context.say("已回填剪贴板");
        });

        Button btnPin = new Button("收藏/取消");
        btnPin.setOnAction(e -> {
            ClipItem sel = list.getSelectionModel().getSelectedItem();
            if (sel == null) return;
            sel.pinned = !sel.pinned;
            sortAndFilter(search.getText());
            saveStore();
        });

        Button btnDelete = new Button("删除");
        btnDelete.setOnAction(e -> {
            ClipItem sel = list.getSelectionModel().getSelectedItem();
            if (sel == null) return;
            items.removeIf(x -> x != null && x.id.equals(sel.id));
            sortAndFilter(search.getText());
            saveStore();
        });

        Button btnClear = new Button("清空(不含收藏)");
        btnClear.setOnAction(e -> {
            items.removeIf(x -> x != null && !x.pinned);
            sortAndFilter(search.getText());
            saveStore();
        });

        HBox top = new HBox(8, new Label("搜索:"), search);
        HBox.setHgrow(search, Priority.ALWAYS);

        HBox actions = new HBox(8, btnCopyBack, btnPin, btnDelete, btnClear);

        VBox left = new VBox(8, top, list, actions);
        VBox.setVgrow(list, Priority.ALWAYS);
        left.setPrefWidth(520);

        root.setLeft(left);
        root.setCenter(preview);

        search.textProperty().addListener((obs, ov, nv) -> sortAndFilter(nv));
        sortAndFilter("");

        return root;
    }

    private HBox row(String label, Control control) {
        HBox box = new HBox(10, new Label(label), control);
        box.setPadding(new Insets(2, 0, 2, 0));
        return box;
    }

    private void restartPolling() {
        stopPolling();
        if (context == null) return;
        Config cfg = config == null ? new Config() : config;
        if (!cfg.enabled) return;

        final long intervalNs = Math.max(150, cfg.pollIntervalMs) * 1_000_000L;

        poller = new AnimationTimer() {
            long last = 0;

            @Override
            public void handle(long now) {
                if (now - last < intervalNs) return;
                last = now;

                try {
                    Clipboard cb = Clipboard.getSystemClipboard();
                    if (cb == null || !cb.hasString()) return;
                    String s = cb.getString();
                    if (s == null) return;
                    s = s.trim();
                    if (s.isEmpty()) return;
                    if (s.equals(lastSeen)) return;
                    lastSeen = s;

                    Config cfg2 = config == null ? new Config() : config;
                    if (s.length() > cfg2.maxChars) {
                        s = s.substring(0, cfg2.maxChars);
                    }

                    String text = s;
                    Platform.runLater(() -> addClip(text));
                } catch (Exception ignored) {
                }
            }
        };
        poller.start();
    }

    private void stopPolling() {
        if (poller != null) {
            poller.stop();
            poller = null;
        }
    }

    private void addClip(String text) {
        if (text == null || text.isBlank()) return;

        // 去重：5 秒内相同内容只保留一条（提升低操作体验）
        long now = System.currentTimeMillis();
        for (ClipItem it : items) {
            if (it == null || it.text == null) continue;
            if (it.text.equals(text) && (now - it.createdAt) <= 5000) {
                it.createdAt = now;
                sortAndFilter(null);
                return;
            }
        }

        ClipItem ci = new ClipItem();
        ci.id = UUID.randomUUID().toString();
        ci.text = text;
        ci.createdAt = now;
        ci.pinned = false;
        items.add(ci);

        // 超限裁剪：优先删除最旧且非收藏
        int max = (config == null) ? 400 : Math.max(10, config.maxItems);
        if (items.size() > max) {
            items.sort(Comparator.comparingLong(a -> a == null ? Long.MAX_VALUE : -a.createdAt));
            while (items.size() > max) {
                ClipItem last = items.get(items.size() - 1);
                if (last != null && last.pinned) {
                    boolean removed = false;
                    for (int i = items.size() - 1; i >= 0; i--) {
                        ClipItem x = items.get(i);
                        if (x != null && !x.pinned) {
                            items.remove(i);
                            removed = true;
                            break;
                        }
                    }
                    if (!removed) break;
                } else {
                    items.remove(items.size() - 1);
                }
            }
        }

        sortAndFilter(null);
        saveStore();
    }

    private void sortAndFilter(String query) {
        String q = (query == null) ? "" : query.trim().toLowerCase(Locale.ROOT);

        List<ClipItem> snapshot = new ArrayList<>(items);
        snapshot.sort((a, b) -> {
            boolean ap = a != null && a.pinned;
            boolean bp = b != null && b.pinned;
            if (ap != bp) return ap ? -1 : 1;
            long at = a == null ? 0 : a.createdAt;
            long bt = b == null ? 0 : b.createdAt;
            return Long.compare(bt, at);
        });

        filtered.setAll(snapshot.stream().filter(it -> {
            if (it == null || it.text == null) return false;
            if (q.isEmpty()) return true;
            return it.text.toLowerCase(Locale.ROOT).contains(q);
        }).toList());
    }

    private File storeFile() {
        PetContext c = context;
        if (c == null) return new File(STORE_FILE);
        File dir = c.getDataFolder();
        if (dir != null && !dir.exists()) dir.mkdirs();
        return new File(dir, STORE_FILE);
    }

    private void loadStore() {
        try {
            File f = storeFile();
            if (!f.exists()) return;
            ClipStore st = mapper.readValue(f, ClipStore.class);
            if (st == null || st.items == null) return;
            items.setAll(st.items);
            sortAndFilter("");
        } catch (Exception ignored) {
        }
    }

    private void saveStore() {
        try {
            File f = storeFile();
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            if (f.exists()) {
                try {
                    Files.copy(f.toPath(), new File(parent, f.getName() + ".bak").toPath(), StandardCopyOption.REPLACE_EXISTING);
                } catch (Exception ignored) {
                }
            }

            ClipStore st = new ClipStore();
            st.items = new ArrayList<>(items);
            mapper.writeValue(f, st);
        } catch (Exception ignored) {
        }
    }

    private Config loadConfig(PetContext ctx) {
        try {
            File f = ctx.getConfigFile();
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            if (!f.exists()) {
                Config c = new Config();
                mapper.writeValue(f, c);
                return c;
            }
            Config c = mapper.readValue(f, Config.class);
            if (c == null) c = new Config();
            c.sanitize();
            return c;
        } catch (Exception ignored) {
            return new Config();
        }
    }

    private void saveConfig(PetContext ctx, Config cfg) {
        try {
            File f = ctx.getConfigFile();
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            mapper.writeValue(f, cfg);
        } catch (Exception ignored) {
        }
    }

    public static final class ClipStore {
        public List<ClipItem> items = new ArrayList<>();
    }

    public static final class ClipItem {
        public String id;
        public String text;
        public long createdAt;
        public boolean pinned;
    }

    public static final class Config {
        public boolean enabled = true;
        public int pollIntervalMs = 350;
        public int maxItems = 400;
        public int maxChars = 8000;

        public void sanitize() {
            if (pollIntervalMs < 150) pollIntervalMs = 150;
            if (pollIntervalMs > 5000) pollIntervalMs = 5000;
            if (maxItems < 10) maxItems = 10;
            if (maxItems > 2000) maxItems = 2000;
            if (maxChars < 200) maxChars = 200;
            if (maxChars > 50000) maxChars = 50000;
        }
    }
}
