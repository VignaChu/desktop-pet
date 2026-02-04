package fun.vignachu.pet;

import fun.vignachu.pet.util.CrashLogger;

public class Launcher {
    public static void main(String[] args) {
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> CrashLogger.log(e));
        CrashLogger.info("Launcher.main entered");
        try {
            javafx.application.Application.launch(App.class, args);
        } catch (Throwable t) {
            var logFile = CrashLogger.log(t);
            CrashLogger.info("Launcher.main caught exception: " + t.getClass().getName() + ": " + t.getMessage());
            try {
                javax.swing.JOptionPane.showMessageDialog(
                        null,
                        "应用启动失败。\n\n错误日志：\n" + logFile.getAbsolutePath() + "\n\n" +
                                "你可以把 crash.log 发给我，我帮你定位原因。",
                        "DesktopPet 启动失败",
                        javax.swing.JOptionPane.ERROR_MESSAGE
                );
            } catch (Throwable ignored) {
                // ignore any secondary UI failures
            }
        }
    }
}