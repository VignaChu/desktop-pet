package fun.vignachu.pet.plugin;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import fun.vignachu.pet.api.PetContext;
import fun.vignachu.pet.api.PetPlugin;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import org.kordamp.ikonli.javafx.FontIcon;

import java.awt.Desktop;
import java.io.File;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class EatFilePlugin implements PetPlugin {
    private static final String ID = "fun.vignachu.plugin.eatfile";
    private static final String WORK_PLUGIN_ID = "fun.vignachu.plugin.work";

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);

    private volatile EatConfig config;
    private Object fileDropHandle;

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getName() {
        return "吃文件插件";
    }

    @Override
    public void onEnable(PetContext context) {
        config = loadConfig(context);

        fileDropHandle = context.addFileDropHandler(files -> {
            try {
                handleFiles(context, files);
            } catch (Exception e) {
                e.printStackTrace();
                context.say("吃坏肚子了…（处理文件失败）");
            }
        });

        Platform.runLater(() -> {
            context.addMenuItem("吃文件：说明", () -> context.say("把文件拖到我身上，我就能吃掉它！"));
            context.say("（吃文件插件已启用）把文件拖到我身上试试");
        });
    }

    @Override
    public void onDisable(PetContext context) {
        try {
            if (fileDropHandle != null) {
                context.removeFileDropHandler(fileDropHandle);
                fileDropHandle = null;
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public Node createConfigPane(PetContext context) {
        EatConfig cfg = loadConfig(context);

        VBox root = new VBox(10);
        root.setPadding(new Insets(12));

        Label title = new Label("吃文件插件设置");

        TextField phrase = new TextField(cfg.phrase);
        phrase.setPromptText("吃到文件后说的话，例如：味真足");

        Spinner<Double> hungerGain = new Spinner<>(0.0, 100.0, cfg.hungerGain, 1.0);
        hungerGain.setEditable(true);

        CheckBox moveToTrash = new CheckBox("移动到回收站（推荐）");
        moveToTrash.setSelected(cfg.moveToTrash);

        CheckBox acceptFolders = new CheckBox("允许吃文件夹（不推荐）");
        acceptFolders.setSelected(cfg.acceptFolders);

        Button btnSave = new Button("保存");
        btnSave.setGraphic(new FontIcon("fas-save"));

        Button btnReload = new Button("重新加载");
        btnReload.setGraphic(new FontIcon("fas-sync"));

        Label hint = new Label();

        btnSave.setOnAction(e -> {
            EatConfig next = new EatConfig();
            next.phrase = phrase.getText();
            next.hungerGain = hungerGain.getValue();
            next.moveToTrash = moveToTrash.isSelected();
            next.acceptFolders = acceptFolders.isSelected();

            if (next.phrase == null || next.phrase.isBlank()) {
                next.phrase = "味真足";
            }

            saveConfig(context, next);
            config = next;
            hint.setText("已保存到: " + context.getConfigFile().getAbsolutePath());
        });

        btnReload.setOnAction(e -> {
            EatConfig reloaded = loadConfig(context);
            phrase.setText(reloaded.phrase);
            hungerGain.getValueFactory().setValue(reloaded.hungerGain);
            moveToTrash.setSelected(reloaded.moveToTrash);
            acceptFolders.setSelected(reloaded.acceptFolders);
            hint.setText("已重新加载");
        });

        root.getChildren().addAll(
                title,
                new Label("吃到文件后台词："),
                phrase,
                new Label("每次吃文件增加饱食度："),
                hungerGain,
                moveToTrash,
                acceptFolders,
                new HBox(10, btnSave, btnReload),
                hint
        );

        return root;
    }

    private void handleFiles(PetContext context, List<File> files) {
        if (files == null || files.isEmpty()) return;

        EatConfig cfg = (config != null) ? config : loadConfig(context);

        int eaten = 0;
        for (File f : files) {
            if (f == null) continue;
            if (f.isDirectory() && !cfg.acceptFolders) continue;

            boolean ok = consumeFile(context, f, cfg);
            if (ok) {
                eaten++;
                addHungerToWorkPlugin(context, cfg.hungerGain);
            }
        }

        if (eaten > 0) {
            String msg = cfg.phrase;
            if (cfg.hungerGain > 0) {
                msg = msg + "（+" + (int) cfg.hungerGain + "饱食）";
            }
            context.say(msg);
        }
    }

    private boolean consumeFile(PetContext context, File file, EatConfig cfg) {
        try {
            if (!file.exists()) return false;

            if (cfg.moveToTrash) {
                try {
                    if (Desktop.isDesktopSupported()) {
                        Desktop d = Desktop.getDesktop();
                        if (d != null) {
                            boolean moved = d.moveToTrash(file);
                            if (moved) return true;
                        }
                    }
                } catch (Throwable ignored) {
                    // fallthrough to fallback
                }
            }

            // fallback 1: delete
            try {
                return Files.deleteIfExists(file.toPath());
            } catch (Exception ignored) {
            }

            // fallback 2: move into plugin data folder
            File dir = new File(context.getDataFolder(), "consumed");
            if (!dir.exists()) dir.mkdirs();
            String ts = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
            File dst = new File(dir, ts + "_" + file.getName());
            Files.move(file.toPath(), dst.toPath());
            return true;
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
    }

    private void addHungerToWorkPlugin(PetContext context, double delta) {
        if (delta <= 0) return;

        try {
            File workDataDir = context.resolvePluginDataFolder(WORK_PLUGIN_ID);
            if (workDataDir == null) return;
            if (!workDataDir.exists()) workDataDir.mkdirs();

            File file = new File(workDataDir, "pets.json");

            Map<String, Map<String, Object>> all = readWorkPets(file);
            String petKey = context.getCurrentPetName();
            if (petKey == null || petKey.isBlank()) petKey = "default";

            Map<String, Object> stats = all.get(petKey);
            if (stats == null) {
                stats = new LinkedHashMap<>();
                stats.put("money", 0.0);
                stats.put("hunger", 100.0);
                stats.put("fatigue", 0.0);
                all.put(petKey, stats);
            }

            double hunger = asDouble(stats.get("hunger"), 100.0);
            hunger = Math.max(0.0, Math.min(100.0, hunger + delta));
            stats.put("hunger", hunger);

            // 保持字段存在
            if (!stats.containsKey("money")) stats.put("money", 0.0);
            if (!stats.containsKey("fatigue")) stats.put("fatigue", 0.0);

            MAPPER.writerWithDefaultPrettyPrinter().writeValue(file, all);
        } catch (Exception ignored) {
        }
    }

    private Map<String, Map<String, Object>> readWorkPets(File file) {
        try {
            if (file != null && file.exists()) {
                return MAPPER.readValue(file, new TypeReference<Map<String, Map<String, Object>>>() {});
            }
        } catch (Exception ignored) {
        }
        return new LinkedHashMap<>();
    }

    private static double asDouble(Object v, double def) {
        if (v instanceof Number) return ((Number) v).doubleValue();
        if (v instanceof String) {
            try {
                return Double.parseDouble(((String) v).trim());
            } catch (Exception ignored) {
            }
        }
        return def;
    }

    private EatConfig loadConfig(PetContext context) {
        try {
            File file = context.getConfigFile();
            if (file == null) return new EatConfig();
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();

            if (!file.exists()) {
                EatConfig cfg = new EatConfig();
                saveConfig(context, cfg);
                return cfg;
            }
            return MAPPER.readValue(file, EatConfig.class);
        } catch (Exception e) {
            return new EatConfig();
        }
    }

    private void saveConfig(PetContext context, EatConfig cfg) {
        try {
            File file = context.getConfigFile();
            if (file == null) return;
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(file, cfg);
        } catch (Exception ignored) {
        }
    }

    public static final class EatConfig {
        public String phrase = "味真足";
        public double hungerGain = 10.0;
        public boolean moveToTrash = true;
        public boolean acceptFolders = false;

        public EatConfig() {
        }
    }
}
