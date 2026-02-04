package fun.vignachu.pet.util;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.time.LocalDateTime;

public final class CrashLogger {
    private CrashLogger() {
    }

    public static File info(String message) {
        File dir = new File(AppPaths.getAppDataDir(), "logs");
        if (!dir.exists()) dir.mkdirs();

        File logFile = new File(dir, "app.log");
        try (PrintWriter pw = new PrintWriter(new FileWriter(logFile, true))) {
            pw.println("[" + LocalDateTime.now() + "] " + message);
        } catch (Exception ignored) {
        }
        return logFile;
    }

    public static File log(Throwable t) {
        File dir = new File(AppPaths.getAppDataDir(), "logs");
        if (!dir.exists()) dir.mkdirs();

        File logFile = new File(dir, "crash.log");
        try (PrintWriter pw = new PrintWriter(new FileWriter(logFile, true))) {
            pw.println("==== " + LocalDateTime.now() + " ====");
            t.printStackTrace(pw);
            pw.println();
        } catch (Exception ignored) {
        }
        return logFile;
    }
}
