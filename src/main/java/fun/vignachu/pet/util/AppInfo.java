package fun.vignachu.pet.util;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Properties;

public final class AppInfo {
    private AppInfo() {
    }

    public static String getName() {
        String v = readAboutProperty("name");
        return (v == null || v.isBlank()) ? "DesktopPet" : v.trim();
    }

    public static String getAuthor() {
        String v = readAboutProperty("author");
        return (v == null || v.isBlank()) ? "" : v.trim();
    }

    public static String getDescription() {
        String v = readAboutProperty("description");
        return (v == null || v.isBlank()) ? "" : v.trim();
    }

    public static String getVersion() {
        // 0) Allow overriding via about.properties (also used for filtered build-time injection)
        String fromAbout = readAboutProperty("version");
        if (fromAbout != null && !fromAbout.isBlank() && !fromAbout.contains("${")) return fromAbout.trim();

        // 1) Prefer Maven pom.properties (works for both IDE run and packaged jar)
        String fromPom = readPomPropertiesVersion();
        if (fromPom != null && !fromPom.isBlank()) return fromPom.trim();

        // 2) Fallback to manifest Implementation-Version if present
        try {
            Package pkg = AppInfo.class.getPackage();
            if (pkg != null) {
                String v = pkg.getImplementationVersion();
                if (v != null && !v.isBlank()) return v.trim();
            }
        } catch (Exception ignored) {
        }

        return "dev";
    }

    private static String readPomPropertiesVersion() {
        Properties p = new Properties();
        try (InputStream in = AppInfo.class.getClassLoader().getResourceAsStream(
                "META-INF/maven/fun.vignachu/desktop-pet/pom.properties")) {
            if (in == null) return null;
            p.load(in);
            return p.getProperty("version");
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String readAboutProperty(String key) {
        Objects.requireNonNull(key, "key");
        Properties p = new Properties();
        try (InputStream in = AppInfo.class.getClassLoader().getResourceAsStream("fun/vignachu/pet/about.properties")) {
            if (in == null) return null;
            // Java 9+ supports loading Properties from a Reader; we treat our resources as UTF-8.
            p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            return p.getProperty(key);
        } catch (IOException ignored) {
            return null;
        }
    }
}
