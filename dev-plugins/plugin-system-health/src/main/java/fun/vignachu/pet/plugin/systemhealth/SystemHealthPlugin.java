package fun.vignachu.pet.plugin.systemhealth;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import fun.vignachu.pet.api.PetContext;
import fun.vignachu.pet.api.PetPlugin;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextArea;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

public class SystemHealthPlugin implements PetPlugin {
    private static final String ID = "fun.vignachu.plugin.systemhealth";

    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private PetContext context;
    private volatile Config config = new Config();

    private ScheduledExecutorService scheduler;

    private Label statusLine;
    private TextArea details;

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getName() {
        return "系统状态与健康";
    }

    @Override
    public void onEnable(PetContext context) {
        this.context = context;
        this.config = loadConfig(context);

        statusLine = new Label("系统: --");
        statusLine.setStyle("-fx-text-fill: #333;");
        context.addStatusItem("系统", statusLine);

        details = new TextArea();
        details.setEditable(false);
        details.setWrapText(false);
        details.setStyle("-fx-font-family: 'Consolas'; -fx-font-size: 12px;");
        details.setPrefRowCount(12);
        details.setMinHeight(220);
        details.setText("正在采样系统状态...\n");

        context.addDashboardTab("系统健康", buildDashboard());

        startScheduler();
        Platform.runLater(this::sampleAndUpdate);
    }

    @Override
    public void onDisable(PetContext context) {
        stopScheduler();
    }

    @Override
    public Node createConfigPane(PetContext ctx) {
        Config cfg = loadConfig(ctx);

        VBox root = new VBox(10);
        root.setPadding(new Insets(12));

        Spinner<Integer> interval = new Spinner<>(1, 60, cfg.refreshSeconds, 1);
        interval.setEditable(true);

        CheckBox enableSay = new CheckBox("健康提示用桌宠说话（谨慎开启）");
        enableSay.setSelected(cfg.sayTips);

        Spinner<Integer> cpuWarn = new Spinner<>(1, 100, cfg.cpuWarnPercent, 1);
        cpuWarn.setEditable(true);

        Spinner<Integer> memWarn = new Spinner<>(1, 100, cfg.memWarnPercent, 1);
        memWarn.setEditable(true);

        Button save = new Button("保存");
        save.setOnAction(e -> {
            Config next = new Config();
            next.refreshSeconds = interval.getValue();
            next.sayTips = enableSay.isSelected();
            next.cpuWarnPercent = cpuWarn.getValue();
            next.memWarnPercent = memWarn.getValue();
            next.sanitize();
            config = next;
            saveConfig(ctx, next);
            restartScheduler();
            new Alert(Alert.AlertType.INFORMATION, "已保存到: " + ctx.getConfigFile().getAbsolutePath()).show();
        });

        root.getChildren().addAll(
                new Label("系统状态与健康设置"),
                new Separator(),
                new Label("刷新间隔(秒)："), interval,
                enableSay,
                new Separator(),
                new Label("CPU 预警阈值(%)："), cpuWarn,
                new Label("内存 预警阈值(%)："), memWarn,
                save
        );
        return root;
    }

    private Node buildDashboard() {
        VBox root = new VBox(8);
        root.setPadding(new Insets(10));

        Label tip = new Label("展示 CPU/内存/磁盘使用情况（电量/网速因系统限制可能显示为 N/A）。");
        tip.setStyle("-fx-text-fill: #666;");
        details.setPrefWidth(600);

        root.getChildren().addAll(tip, details);
        VBox.setVgrow(details, Priority.ALWAYS);
        return root;
    }

    private void startScheduler() {
        stopScheduler();
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "system-health");
            t.setDaemon(true);
            return t;
        });

        scheduler.scheduleAtFixedRate(this::sampleAndUpdate, 0, Math.max(1, config.refreshSeconds), TimeUnit.SECONDS);
    }

    private void restartScheduler() {
        if (context == null) return;
        startScheduler();
    }

    private void stopScheduler() {
        if (scheduler != null) {
            try {
                scheduler.shutdownNow();
            } catch (Exception ignored) {
            }
            scheduler = null;
        }
    }

    private void sampleAndUpdate() {
        try {
            Snapshot s = Snapshot.capture();
            String status = "CPU " + pct(s.cpuLoad)
                    + "  MEM " + pct(s.memUsedRatio)
                    + "  NET " + rate(s.netDownBps) + "↓ " + rate(s.netUpBps) + "↑";
            String text = s.toMultilineText();

            Platform.runLater(() -> {
                if (statusLine != null) statusLine.setText("系统: " + status);
                if (details != null) details.setText(text);
            });

            maybeSayTip(s);
        } catch (Throwable e) {
            // 不要静默吞异常，否则用户只会看到“系统健康什么都没显示”。
            e.printStackTrace();

            String msg = "系统健康采样失败：" + e.getClass().getSimpleName();
            String detail = msg + (e.getMessage() == null ? "" : ("\n" + e.getMessage()));
            Platform.runLater(() -> {
                if (statusLine != null) statusLine.setText("系统: ERROR");
                if (details != null) details.setText(detail);
            });
        }
    }

    private void maybeSayTip(Snapshot s) {
        if (context == null) return;
        Config cfg = config == null ? new Config() : config;
        if (!cfg.sayTips) return;

        boolean cpuHigh = (s.cpuLoad >= 0) && (s.cpuLoad * 100.0 >= cfg.cpuWarnPercent);
        boolean memHigh = (s.memUsedRatio >= 0) && (s.memUsedRatio * 100.0 >= cfg.memWarnPercent);
        if (!cpuHigh && !memHigh) return;

        // 简单去抖：30 秒内只说一次
        long now = System.currentTimeMillis();
        if (now - cfg._lastSayAtMs < 30_000L) return;
        cfg._lastSayAtMs = now;

        if (cpuHigh && memHigh) context.say("系统有点吃紧：CPU 和内存都很高，考虑关掉一些程序？");
        else if (cpuHigh) context.say("CPU 使用率有点高，电脑在努力干活中。");
        else context.say("内存占用有点高，可能需要清理一下后台程序。");
    }

    private static String pct(double ratio) {
        if (ratio < 0) return "N/A";
        return String.format(Locale.ROOT, "%.0f%%", ratio * 100.0);
    }

    private static String rate(double bps) {
        if (bps < 0) return "N/A";
        double v = bps;
        String[] u = {"B/s", "KB/s", "MB/s", "GB/s"};
        int i = 0;
        while (v >= 1024 && i < u.length - 1) {
            v /= 1024;
            i++;
        }
        return String.format(Locale.ROOT, "%.1f%s", v, u[i]);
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

    public static final class Config {
        public int refreshSeconds = 2;
        public boolean sayTips = false;
        public int cpuWarnPercent = 90;
        public int memWarnPercent = 90;

        // runtime-only
        public transient long _lastSayAtMs = 0;

        public void sanitize() {
            if (refreshSeconds < 1) refreshSeconds = 1;
            if (refreshSeconds > 60) refreshSeconds = 60;
            if (cpuWarnPercent < 1) cpuWarnPercent = 1;
            if (cpuWarnPercent > 100) cpuWarnPercent = 100;
            if (memWarnPercent < 1) memWarnPercent = 1;
            if (memWarnPercent > 100) memWarnPercent = 100;
        }
    }

    public static final class Snapshot {
        public final Instant at;
        public final double cpuLoad;       // 0..1 or -1
        public final long memTotal;        // bytes
        public final long memFree;         // bytes
        public final long memUsed;         // bytes
        public final double memUsedRatio;  // 0..1 or -1
        public final List<Disk> disks;

        public final double netDownBps;    // bytes/sec or -1
        public final double netUpBps;      // bytes/sec or -1

        private Snapshot(Instant at,
                         double cpuLoad,
                         long memTotal,
                         long memFree,
                         long memUsed,
                         double memUsedRatio,
                         List<Disk> disks,
                         double netDownBps,
                         double netUpBps) {
            this.at = at;
            this.cpuLoad = cpuLoad;
            this.memTotal = memTotal;
            this.memFree = memFree;
            this.memUsed = memUsed;
            this.memUsedRatio = memUsedRatio;
            this.disks = disks;
            this.netDownBps = netDownBps;
            this.netUpBps = netUpBps;
        }

        public static Snapshot capture() {
            Instant at = Instant.now();

            double cpu = -1;
            long total = -1;
            long free = -1;

            try {
                java.lang.management.OperatingSystemMXBean base = ManagementFactory.getOperatingSystemMXBean();
                try {
                    Class<?> mx = Class.forName("com.sun.management.OperatingSystemMXBean");
                    if (mx.isInstance(base)) {
                        Method mCpu = mx.getMethod("getSystemCpuLoad");
                        Method mTotal = mx.getMethod("getTotalPhysicalMemorySize");
                        Method mFree = mx.getMethod("getFreePhysicalMemorySize");

                        Object loadObj = mCpu.invoke(base);
                        if (loadObj instanceof Double d && !Double.isNaN(d) && d >= 0) cpu = d;

                        Object totalObj = mTotal.invoke(base);
                        Object freeObj = mFree.invoke(base);
                        if (totalObj instanceof Long t && freeObj instanceof Long f) {
                            if (t > 0 && f >= 0) {
                                total = t;
                                free = f;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            } catch (Exception ignored) {
            }

            long used = (total > 0 && free >= 0) ? (total - free) : -1;
            double usedRatio = (total > 0 && used >= 0) ? (used / (double) total) : -1;

            List<Disk> disks = new ArrayList<>();
            try {
                File[] roots = File.listRoots();
                if (roots != null) {
                    for (File r : roots) {
                        try {
                            Path root = r.toPath();
                            FileStore store = Files.getFileStore(root);
                            long dt = store.getTotalSpace();
                            long df = store.getUsableSpace();
                            long du = (dt > 0 && df >= 0) ? (dt - df) : -1;
                            double dr = (dt > 0 && du >= 0) ? (du / (double) dt) : -1;
                            disks.add(new Disk(root.toString(), dt, df, du, dr));
                        } catch (Exception ignored) {
                        }
                    }
                }
            } catch (Exception ignored) {
            }

            NetRate r = NetSampler.sample();
            return new Snapshot(at, cpu, total, free, used, usedRatio, disks, r.downBps, r.upBps);
        }

        public String toMultilineText() {
            StringBuilder sb = new StringBuilder();
            sb.append("采样时间: ").append(TIME_FMT.format(at)).append('\n');
            sb.append("CPU: ").append(pct(cpuLoad)).append('\n');
            sb.append("MEM: ")
                    .append(bytes(memUsed)).append(" / ")
                    .append(bytes(memTotal))
                    .append(" (")
                    .append(pct(memUsedRatio))
                    .append(")")
                    .append('\n');
            sb.append("NET: ").append(rate(netDownBps)).append(" ↓  ").append(rate(netUpBps)).append(" ↑").append('\n');
            sb.append('\n');
            sb.append("磁盘:\n");
            for (Disk d : disks) {
                sb.append("- ").append(d.name)
                        .append("  ")
                        .append(bytes(d.used)).append(" / ").append(bytes(d.total))
                        .append(" (")
                        .append(pct(d.usedRatio))
                        .append(")")
                        .append('\n');
            }
            sb.append('\n');
            sb.append("健康提示（简版）:\n");
            if (cpuLoad >= 0 && cpuLoad >= 0.9) sb.append("- CPU 很高：可能需要关闭占用程序\n");
            if (memUsedRatio >= 0 && memUsedRatio >= 0.9) sb.append("- 内存很高：考虑释放内存/重启应用\n");
            if ((cpuLoad < 0 || cpuLoad < 0.9) && (memUsedRatio < 0 || memUsedRatio < 0.9)) sb.append("- 当前状态正常\n");
            return sb.toString();
        }

        private static String bytes(long b) {
            if (b < 0) return "N/A";
            double v = b;
            String[] u = {"B", "KB", "MB", "GB", "TB"};
            int i = 0;
            while (v >= 1024 && i < u.length - 1) {
                v /= 1024;
                i++;
            }
            return String.format(Locale.ROOT, "%.1f%s", v, u[i]);
        }

        public static final class Disk {
            public final String name;
            public final long total;
            public final long free;
            public final long used;
            public final double usedRatio;

            public Disk(String name, long total, long free, long used, double usedRatio) {
                this.name = name;
                this.total = total;
                this.free = free;
                this.used = used;
                this.usedRatio = usedRatio;
            }
        }
    }

    private static final class NetRate {
        final long rx;
        final long tx;
        final long atMs;
        final double downBps;
        final double upBps;

        NetRate(long rx, long tx, long atMs, double downBps, double upBps) {
            this.rx = rx;
            this.tx = tx;
            this.atMs = atMs;
            this.downBps = downBps;
            this.upBps = upBps;
        }
    }

    /**
     * 网速采样：优先尝试 netstat -e（轻量、无需 PowerShell），失败再尝试 Get-NetAdapterStatistics。
     * - 返回的是从系统启动累计字节数的差分（bytes/sec）
     * - 第一次采样无法计算速率，会返回 N/A
     */
    private static final class NetSampler {
        private static volatile NetRate prev = null;

        static NetRate sample() {
            long now = System.currentTimeMillis();
            long[] bytes = readBytes();
            long rx = bytes[0];
            long tx = bytes[1];

            if (rx < 0 || tx < 0) {
                return new NetRate(rx, tx, now, -1, -1);
            }

            NetRate p = prev;
            prev = new NetRate(rx, tx, now, -1, -1);

            if (p == null || p.rx < 0 || p.tx < 0) {
                return new NetRate(rx, tx, now, -1, -1);
            }

            long dtMs = Math.max(1, now - p.atMs);
            double dt = dtMs / 1000.0;
            double down = Math.max(0, rx - p.rx) / dt;
            double up = Math.max(0, tx - p.tx) / dt;
            return new NetRate(rx, tx, now, down, up);
        }

        private static long[] readBytes() {
            long[] ns = tryNetstat();
            if (ns[0] >= 0 && ns[1] >= 0) return ns;

            if (isWindows()) {
                long[] ps = tryPowershell();
                if (ps[0] >= 0 && ps[1] >= 0) return ps;
            }
            return new long[] {-1, -1};
        }

        private static boolean isWindows() {
            String os = System.getProperty("os.name");
            return os != null && os.toLowerCase(Locale.ROOT).contains("windows");
        }

        private static long[] tryNetstat() {
            try {
            Process p = new ProcessBuilder("netstat", "-e")
                        .redirectErrorStream(true)
                        .start();
                boolean ok = p.waitFor(1200, TimeUnit.MILLISECONDS);
                if (!ok) {
                    try { p.destroyForcibly(); } catch (Exception ignored) {}
                    return new long[] {-1, -1};
                }
                String out = new String(p.getInputStream().readAllBytes());
                if (out == null || out.isBlank()) return new long[] {-1, -1};

                String[] lines = out.split("\\R");
                for (String line : lines) {
                    String s = line.trim();
                    if (s.isEmpty()) continue;

                    String lower = s.toLowerCase(Locale.ROOT);
                    boolean looksLikeBytesLine = lower.contains("bytes") || s.contains("字节");
                    if (!looksLikeBytesLine) continue;

                    List<Long> nums = extractNumbers(s);
                    if (nums.size() >= 2) {
                        return new long[] {nums.get(0), nums.get(1)};
                    }
                }
            } catch (Exception ignored) {
            }
            return new long[] {-1, -1};
        }

        private static long[] tryPowershell() {
            try {
                // 输出 JSON，尽量规避本地化字段/空格
                String cmd = "Get-NetAdapterStatistics | Select-Object ReceivedBytes,SentBytes | ConvertTo-Json -Compress";
                Process p = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command", cmd)
                        .redirectErrorStream(true)
                        .start();
                boolean ok = p.waitFor(1500, TimeUnit.MILLISECONDS);
                if (!ok) {
                    try { p.destroyForcibly(); } catch (Exception ignored) {}
                    return new long[] {-1, -1};
                }
                String out = new String(p.getInputStream().readAllBytes());
                if (out != null && !out.isBlank()) {
                    ObjectMapper m = new ObjectMapper();
                    String t = out.trim();
                    long rx = 0;
                    long tx = 0;
                    if (t.startsWith("[")) {
                        List list = m.readValue(t, List.class);
                        for (Object o : list) {
                            if (!(o instanceof Map map)) continue;
                            rx += toLong(map.get("ReceivedBytes"));
                            tx += toLong(map.get("SentBytes"));
                        }
                    } else {
                        Map map = m.readValue(t, Map.class);
                        rx += toLong(map.get("ReceivedBytes"));
                        tx += toLong(map.get("SentBytes"));
                    }
                    if (rx <= 0 && tx <= 0) return new long[] {-1, -1};
                    return new long[] {rx, tx};
                }

                // fallback to pwsh if available
                Process p2 = new ProcessBuilder("pwsh", "-NoProfile", "-NonInteractive", "-Command", cmd)
                        .redirectErrorStream(true)
                        .start();
                boolean ok2 = p2.waitFor(1500, TimeUnit.MILLISECONDS);
                if (!ok2) {
                    try { p2.destroyForcibly(); } catch (Exception ignored) {}
                    return new long[] {-1, -1};
                }
                String out2 = new String(p2.getInputStream().readAllBytes());
                if (out2 == null || out2.isBlank()) return new long[] {-1, -1};

                ObjectMapper m = new ObjectMapper();
                String t = out2.trim();
                long rx = 0;
                long tx = 0;
                if (t.startsWith("[")) {
                    List list = m.readValue(t, List.class);
                    for (Object o : list) {
                        if (!(o instanceof Map map)) continue;
                        rx += toLong(map.get("ReceivedBytes"));
                        tx += toLong(map.get("SentBytes"));
                    }
                } else {
                    Map map = m.readValue(t, Map.class);
                    rx += toLong(map.get("ReceivedBytes"));
                    tx += toLong(map.get("SentBytes"));
                }
                if (rx <= 0 && tx <= 0) return new long[] {-1, -1};
                return new long[] {rx, tx};
            } catch (Exception ignored) {
                return new long[] {-1, -1};
            }
        }

        private static List<Long> extractNumbers(String s) {
            List<Long> nums = new ArrayList<>();
            StringBuilder cur = new StringBuilder();
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c >= '0' && c <= '9') {
                    cur.append(c);
                } else {
                    if (cur.length() > 0) {
                        try {
                            nums.add(Long.parseLong(cur.toString()));
                        } catch (Exception ignored) {
                        }
                        cur.setLength(0);
                    }
                }
            }
            if (cur.length() > 0) {
                try {
                    nums.add(Long.parseLong(cur.toString()));
                } catch (Exception ignored) {
                }
            }
            return nums;
        }

        private static long toLong(Object v) {
            if (v == null) return 0;
            if (v instanceof Number n) return n.longValue();
            try {
                return Long.parseLong(String.valueOf(v).trim());
            } catch (Exception ignored) {
                return 0;
            }
        }
    }
}
