package fun.vignachu.pet.service;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import fun.vignachu.pet.model.SkinData;
import fun.vignachu.pet.util.AppPaths;
import javafx.scene.image.Image;

public class SkinManager {
    private final ObjectMapper mapper = new ObjectMapper();

    private final Map<String, List<Image>> imageCache = new ConcurrentHashMap<>();

    private File skinsDir() {
        return AppPaths.getSkinsDir();
    }

    /**
     * 扫描 skins 文件夹
     */
    public List<String> scanAvailableSkins() {
        List<String> skinNames = new ArrayList<>();
        File skinsDir = skinsDir();

        if (!skinsDir.exists()) {
            boolean created = skinsDir.mkdirs();
            if (created) System.out.println("已创建默认皮肤目录: " + skinsDir.getAbsolutePath());
            return skinNames;
        }

        File[] subDirs = skinsDir.listFiles(File::isDirectory);
        if (subDirs != null) {
            for (File folder : subDirs) {
                if (new File(folder, "skin.json").exists()) {
                    skinNames.add(folder.getName());
                }
            }
        }
        skinNames.sort(Comparator.comparing(String::toLowerCase));
        return skinNames;
    }

    /**
     * 读取配置
     */
    public SkinData loadSkinConfig(String skinName) {
        File jsonFile = new File(new File(skinsDir(), skinName), "skin.json");
        if (!jsonFile.exists()) return null;

        try {
            return mapper.readValue(jsonFile, SkinData.class);
        } catch (IOException e) {
            System.err.println("解析 skin.json 失败: " + skinName);
            e.printStackTrace();
            return null;
        }
    }

    /**
     * ✅ 新增：保存配置到 JSON
     */
    public void saveSkinConfig(String skinName, SkinData data) {
        File jsonFile = new File(new File(skinsDir(), skinName), "skin.json");
        try {
            // 开启缩进，让生成的 JSON 好看一点
            mapper.enable(SerializationFeature.INDENT_OUTPUT);
            mapper.writeValue(jsonFile, data);
            System.out.println("✅ 配置文件已保存: " + jsonFile.getAbsolutePath());
        } catch (IOException e) {
            System.err.println("❌ 保存配置失败: " + e.getMessage());
            e.printStackTrace();
        }
    }

    /**
     * 加载图片序列
     */
    public List<Image> loadSkinImages(String skinName, String prefix) {
        return loadSkinImages(skinName, prefix, 0);
    }

    /**
     * 加载图片序列（可指定目标宽度，开启 backgroundLoading 提升启动响应速度）。
     */
    public List<Image> loadSkinImages(String skinName, String prefix, double requestedWidth) {
        if (skinName == null || skinName.isBlank()) return Collections.emptyList();
        if (prefix == null || prefix.isEmpty()) return Collections.emptyList();

        int w = (requestedWidth > 0) ? (int) Math.round(requestedWidth) : 0;
        String cacheKey = skinName + "|" + prefix + "|" + w;
        List<Image> cached = imageCache.get(cacheKey);
        if (cached != null) return cached;

        File imgDir = new File(new File(skinsDir(), skinName), "img");
        if (!imgDir.exists() || !imgDir.isDirectory()) return Collections.emptyList();

        File[] candidates = imgDir.listFiles((dir, name) -> name != null && name.startsWith(prefix) && name.endsWith(".png"));
        if (candidates == null || candidates.length == 0) return Collections.emptyList();

        // 按数字后缀排序：prefix0.png, prefix1.png ...
        Arrays.sort(candidates, Comparator.comparingInt(f -> extractIndex(f.getName(), prefix)));

        List<Image> images = new ArrayList<>(candidates.length);
        for (File imgFile : candidates) {
            try {
                String uri = imgFile.toURI().toString();
                // backgroundLoading=true：避免在 FX 线程阻塞解码/IO
                Image img = new Image(uri, w, 0, true, true, true);
                images.add(img);
            } catch (Exception e) {
                System.err.println("加载图片失败: " + imgFile.getAbsolutePath());
            }
        }

        List<Image> unmodifiable = Collections.unmodifiableList(images);
        imageCache.put(cacheKey, unmodifiable);
        return unmodifiable;
    }

    private static int extractIndex(String fileName, String prefix) {
        if (fileName == null) return Integer.MAX_VALUE;
        int start = prefix.length();
        int end = fileName.length() - 4; // .png
        if (start >= end) return Integer.MAX_VALUE;
        try {
            return Integer.parseInt(fileName.substring(start, end));
        } catch (Exception ignored) {
            return Integer.MAX_VALUE;
        }
    }
}