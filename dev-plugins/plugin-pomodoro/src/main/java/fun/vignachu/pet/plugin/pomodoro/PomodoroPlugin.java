package fun.vignachu.pet.plugin.pomodoro;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import fun.vignachu.pet.api.PetContext;
import fun.vignachu.pet.api.PetPlugin;
import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

public class PomodoroPlugin implements PetPlugin {
    private static final String ID = "fun.vignachu.plugin.pomodoro";

    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private PetContext context;
    private volatile Config config = new Config();

    private enum Phase { WORK, SHORT_BREAK, LONG_BREAK }

    private volatile boolean running = false;
    private volatile boolean paused = false;
    private volatile Phase phase = Phase.WORK;
    private volatile long phaseEndAtMs = 0;
    private volatile int completedWorkSessions = 0;

    private AnimationTimer timer;

    private Label statusLabel;

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getName() {
        return "番茄钟与专注";
    }

    @Override
    public Node createConfigPane(PetContext ctx) {
        Config cfg = loadConfig(ctx);

        VBox root = new VBox(10);
        root.setPadding(new Insets(12));

        Spinner<Integer> workMin = new Spinner<>(1, 180, cfg.workMinutes, 1);
        workMin.setEditable(true);

        Spinner<Integer> shortBreakMin = new Spinner<>(1, 60, cfg.shortBreakMinutes, 1);
        shortBreakMin.setEditable(true);

        Spinner<Integer> longBreakMin = new Spinner<>(1, 120, cfg.longBreakMinutes, 1);
        longBreakMin.setEditable(true);

        Spinner<Integer> cycles = new Spinner<>(1, 12, cfg.cyclesBeforeLongBreak, 1);
        cycles.setEditable(true);

        CheckBox lockMovement = new CheckBox("专注模式：番茄钟运行时锁定桌宠移动");
        lockMovement.setSelected(cfg.lockMovementInFocus);

        CheckBox autoStartBreak = new CheckBox("工作结束后自动进入休息");
        autoStartBreak.setSelected(cfg.autoStartBreak);

        CheckBox autoStartWork = new CheckBox("休息结束后自动进入工作");
        autoStartWork.setSelected(cfg.autoStartWork);

        Button save = new Button("保存");
        save.setOnAction(e -> {
            Config next = new Config();
            next.workMinutes = workMin.getValue();
            next.shortBreakMinutes = shortBreakMin.getValue();
            next.longBreakMinutes = longBreakMin.getValue();
            next.cyclesBeforeLongBreak = cycles.getValue();
            next.lockMovementInFocus = lockMovement.isSelected();
            next.autoStartBreak = autoStartBreak.isSelected();
            next.autoStartWork = autoStartWork.isSelected();
            next.sanitize();
            config = next;
            saveConfig(ctx, next);
            new Alert(Alert.AlertType.INFORMATION, "已保存到: " + ctx.getConfigFile().getAbsolutePath()).show();
        });

        root.getChildren().addAll(
                new Label("番茄钟设置"),
                new Separator(),
                row("工作(分钟)", workMin),
                row("短休(分钟)", shortBreakMin),
                row("长休(分钟)", longBreakMin),
                row("几轮后长休", cycles),
                lockMovement,
                autoStartBreak,
                autoStartWork,
                save
        );
        return root;
    }

    @Override
    public void onEnable(PetContext context) {
        this.context = context;
        this.config = loadConfig(context);

        statusLabel = new Label(renderStatus());
        context.addStatusItem("专注", statusLabel);

        context.addMenuItem("番茄钟：开始/继续", this::startOrResume);
        context.addMenuItem("番茄钟：暂停", this::pause);
        context.addMenuItem("番茄钟：停止", this::stop);

        context.addDashboardTab("专注", buildDashboard());

        timer = new AnimationTimer() {
            long last = 0;

            @Override
            public void handle(long now) {
                if (now - last < 250_000_000L) return;
                last = now;
                tick();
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
        try {
            context.setMovementLocked(false);
        } catch (Exception ignored) {
        }
    }

    private Node buildDashboard() {
        VBox root = new VBox(10);
        root.setPadding(new Insets(10));

        Label big = new Label();
        big.setStyle("-fx-font-size: 18px; -fx-font-weight: bold;");

        Label small = new Label();
        small.setStyle("-fx-text-fill: #666;");

        Button btnStart = new Button("开始/继续");
        Button btnPause = new Button("暂停");
        Button btnStop = new Button("停止");

        btnStart.setOnAction(e -> startOrResume());
        btnPause.setOnAction(e -> pause());
        btnStop.setOnAction(e -> stop());

        HBox buttons = new HBox(10, btnStart, btnPause, btnStop);

        Runnable refresh = () -> {
            big.setText(renderStatus());
            small.setText(renderDetail());
        };
        refresh.run();

        // 简单轮询 UI
        AnimationTimer ui = new AnimationTimer() {
            long last = 0;
            @Override
            public void handle(long now) {
                if (now - last < 250_000_000L) return;
                last = now;
                refresh.run();
            }
        };
        ui.start();

        root.getChildren().addAll(big, small, buttons, new Separator(),
                new Label("提示：专注模式会锁定桌宠移动，避免分心。"));
        return root;
    }

    private void startOrResume() {
        Config cfg = config == null ? new Config() : config;
        if (!running) {
            phase = Phase.WORK;
            paused = false;
            running = true;
            phaseEndAtMs = System.currentTimeMillis() + cfg.workMinutes * 60_000L;
            completedWorkSessions = 0;
            say("开始专注：" + cfg.workMinutes + " 分钟");
            applyFocusLock(true);
            updateStatusLabel();
            return;
        }
        if (paused) {
            paused = false;
            // 继续：把剩余时间保持不变（phaseEndAtMs 需要平移）
            long remaining = remainingMs();
            phaseEndAtMs = System.currentTimeMillis() + Math.max(0, remaining);
            say("继续" + phaseName());
            applyFocusLock(true);
            updateStatusLabel();
        }
    }

    private void pause() {
        if (!running || paused) return;
        paused = true;
        applyFocusLock(false);
        say("已暂停：" + phaseName());
        updateStatusLabel();
    }

    private void stop() {
        if (!running) return;
        running = false;
        paused = false;
        completedWorkSessions = 0;
        applyFocusLock(false);
        say("已停止番茄钟");
        updateStatusLabel();
    }

    private void tick() {
        if (!running) {
            updateStatusLabel();
            return;
        }
        if (paused) {
            updateStatusLabel();
            return;
        }

        long now = System.currentTimeMillis();
        if (now < phaseEndAtMs) {
            updateStatusLabel();
            return;
        }

        onPhaseFinished();
        updateStatusLabel();
    }

    private void onPhaseFinished() {
        Config cfg = config == null ? new Config() : config;

        if (phase == Phase.WORK) {
            completedWorkSessions++;
            say("专注结束！休息一下吧。");
            applyFocusLock(false);

            boolean longBreak = (completedWorkSessions % cfg.cyclesBeforeLongBreak) == 0;
            phase = longBreak ? Phase.LONG_BREAK : Phase.SHORT_BREAK;
            long mins = longBreak ? cfg.longBreakMinutes : cfg.shortBreakMinutes;
            phaseEndAtMs = System.currentTimeMillis() + mins * 60_000L;

            if (!cfg.autoStartBreak) {
                paused = true;
            }
            return;
        }

        // break finished
        say("休息结束！该继续啦。");
        phase = Phase.WORK;
        long mins = cfg.workMinutes;
        phaseEndAtMs = System.currentTimeMillis() + mins * 60_000L;

        if (!cfg.autoStartWork) {
            paused = true;
            applyFocusLock(false);
        } else {
            applyFocusLock(true);
        }
    }

    private void applyFocusLock(boolean lock) {
        Config cfg = config == null ? new Config() : config;
        if (!cfg.lockMovementInFocus) return;
        try {
            context.setMovementLocked(lock);
        } catch (Exception ignored) {
        }
    }

    private long remainingMs() {
        long now = System.currentTimeMillis();
        return Math.max(0, phaseEndAtMs - now);
    }

    private String renderStatus() {
        if (!running) return "番茄钟：未开始";
        String left = fmtMs(remainingMs());
        String tag = phaseName();
        if (paused) return "番茄钟：已暂停(" + tag + ") " + left;
        return "番茄钟：" + tag + " " + left;
    }

    private String renderDetail() {
        if (!running) return "建议：点击『开始/继续』进入专注。";
        Config cfg = config == null ? new Config() : config;
        return "已完成专注轮数: " + completedWorkSessions + " / " + cfg.cyclesBeforeLongBreak;
    }

    private String phaseName() {
        return switch (phase) {
            case WORK -> "专注";
            case SHORT_BREAK -> "短休";
            case LONG_BREAK -> "长休";
        };
    }

    private String fmtMs(long ms) {
        long s = ms / 1000;
        long m = s / 60;
        long r = s % 60;
        return String.format("%02d:%02d", m, r);
    }

    private void say(String text) {
        try {
            if (context != null) context.say(text);
        } catch (Exception ignored) {
        }
    }

    private void updateStatusLabel() {
        if (statusLabel == null) return;
        String text = renderStatus();
        Platform.runLater(() -> statusLabel.setText(text));
    }

    private HBox row(String label, Control control) {
        HBox box = new HBox(10, new Label(label), control);
        HBox.setHgrow(control, Priority.ALWAYS);
        return box;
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
            if (f.exists()) {
                try {
                    Files.copy(f.toPath(), new File(parent, f.getName() + ".bak").toPath(), StandardCopyOption.REPLACE_EXISTING);
                } catch (Exception ignored) {
                }
            }
            mapper.writeValue(f, cfg);
        } catch (Exception ignored) {
        }
    }

    public static final class Config {
        public int workMinutes = 25;
        public int shortBreakMinutes = 5;
        public int longBreakMinutes = 15;
        public int cyclesBeforeLongBreak = 4;

        public boolean lockMovementInFocus = true;
        public boolean autoStartBreak = true;
        public boolean autoStartWork = true;

        public void sanitize() {
            if (workMinutes < 1) workMinutes = 1;
            if (shortBreakMinutes < 1) shortBreakMinutes = 1;
            if (longBreakMinutes < 1) longBreakMinutes = 1;
            if (cyclesBeforeLongBreak < 1) cyclesBeforeLongBreak = 1;
            if (cyclesBeforeLongBreak > 12) cyclesBeforeLongBreak = 12;
        }
    }
}
