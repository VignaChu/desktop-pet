package fun.vignachu.pet;

import fun.vignachu.pet.api.PetContext;
import fun.vignachu.pet.controller.DashboardController;
import fun.vignachu.pet.controller.PetController;
import fun.vignachu.pet.service.HostPetContext;
import fun.vignachu.pet.util.CrashLogger;
import javafx.animation.PauseTransition;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Alert.AlertType;
import javafx.scene.image.Image;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.util.Duration;

public class App extends Application {

    private DashboardController dashboardController;
    private PetController petController;

    @Override
    public void start(Stage primaryStage) throws Exception {
        try {
            CrashLogger.info("App.start entered");
            // 1. 初始化控制面板
            CrashLogger.info("Loading dashboard.fxml");
            FXMLLoader dashLoader = new FXMLLoader(getClass().getResource("/fun/vignachu/pet/view/dashboard.fxml"));
            Parent dashRoot = dashLoader.load();
            CrashLogger.info("dashboard.fxml loaded");
            this.dashboardController = dashLoader.getController();
            CrashLogger.info("DashboardController acquired");

            Stage dashboardStage = new Stage();
            dashboardStage.setTitle("桌宠控制台");
            dashboardStage.setScene(new Scene(dashRoot));
            dashboardStage.setWidth(900);
            dashboardStage.setHeight(600);
            dashboardStage.centerOnScreen();
            CrashLogger.info("Dashboard stage created");

            // 2. 初始化桌宠窗口
            Stage petStage = new Stage();
            petStage.initStyle(StageStyle.TRANSPARENT);
            petStage.setAlwaysOnTop(true);

            CrashLogger.info("Pet stage created");

            applyAppIcons(dashboardStage, petStage);

            this.petController = new PetController(petStage, dashboardStage);
            CrashLogger.info("PetController created");

            // 3. 先显示（避免加载插件时卡住导致“没反应”）
            petStage.show();
            // 给用户一个可见的入口，但让桌宠先渲染一帧，减少“控制台先出、桌宠很久才出”的观感
            PauseTransition showDash = new PauseTransition(Duration.millis(200));
            showDash.setOnFinished(e -> {
                dashboardStage.show();
                dashboardStage.setAlwaysOnTop(true);
                dashboardStage.toFront();
                dashboardStage.requestFocus();
                PauseTransition unpin = new PauseTransition(Duration.millis(800));
                unpin.setOnFinished(ev -> dashboardStage.setAlwaysOnTop(false));
                unpin.play();
            });
            showDash.play();
            CrashLogger.info("Stages shown (pet + dashboard)");

            // 4. 异步加载插件（避免阻塞 FX 线程）
            loadPluginsAsync();

            // 5. 关闭逻辑
            dashboardStage.setOnCloseRequest(event -> {
                Platform.exit();
                System.exit(0);
            });
            Platform.setImplicitExit(true);
        } catch (Exception e) {
            var logFile = CrashLogger.log(e);
            CrashLogger.info("App.start caught exception: " + e.getClass().getName() + ": " + e.getMessage());
            new Alert(AlertType.ERROR,
                    "应用启动失败。\n\n错误日志：\n" + logFile.getAbsolutePath() + "\n\n" +
                            "你可以把 crash.log 发给我，我帮你定位原因。")
                    .showAndWait();
            Platform.exit();
        }
    }

    private void loadPlugins() {
        PetContext context = new HostPetContext(dashboardController, petController);

        // 1. 获取插件管理器实例
        fun.vignachu.pet.service.PluginManager pm = fun.vignachu.pet.service.PluginManager.getInstance();

        // 2. 把能力(Context)传给管理器
        pm.setContext(context);

        // 3. 开始扫描 plugins 文件夹并加载外部 Jar
        System.out.println("正在扫描外部插件...");
        pm.loadPlugins();
    }

    /**
     * 设置窗口图标与任务栏图标。
     * - JavaFX Stage 图标优先使用 PNG（JavaFX Image 不保证支持 .ico）
     * - Windows exe/安装包图标请在 jpackage 中通过 --icon 指定 .ico
     */
    private void applyAppIcons(Stage... stages) {
        try {
            var pngUrl = getClass().getResource("/fun/vignachu/pet/icon.png");
            if (pngUrl != null) {
                Image fx = new Image(pngUrl.toExternalForm());
                if (!fx.isError()) {
                    for (Stage s : stages) {
                        if (s != null) s.getIcons().add(fx);
                    }
                }
            }

            // 任务栏图标：优先 png，其次 ico（Windows 下 Toolkit 通常能读取 .ico）
            var taskbarUrl = (pngUrl != null) ? pngUrl : getClass().getResource("/fun/vignachu/pet/icon.ico");
            if (taskbarUrl != null) {
                try {
                    if (java.awt.Taskbar.isTaskbarSupported()) {
                        java.awt.Image awtImg = java.awt.Toolkit.getDefaultToolkit().getImage(taskbarUrl);
                        java.awt.Taskbar.getTaskbar().setIconImage(awtImg);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void loadPluginsAsync() {
        Thread t = new Thread(() -> {
            try {
                CrashLogger.info("Plugin loading started");
                loadPlugins();
                CrashLogger.info("Plugin loading finished");
            } catch (Throwable e) {
                CrashLogger.log(e);
                CrashLogger.info("Plugin loading failed: " + e.getClass().getName() + ": " + e.getMessage());
            }
        }, "plugin-loader");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public void stop() throws Exception {
        super.stop();
        System.exit(0);
    }

    public static void main(String[] args) {
        launch(args);
    }
}