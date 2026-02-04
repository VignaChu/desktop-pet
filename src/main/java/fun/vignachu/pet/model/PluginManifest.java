package fun.vignachu.pet.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 插件元信息（存储在 plugins/<pluginId>/plugin.json）。
 *
 * 说明：这里不做强约束，插件作者可按需补充字段；宿主主要依赖 id/依赖列表。
 */
public final class PluginManifest {
    /**
     * 稳定插件 id（建议与 PetPlugin.getId() 一致）。
     */
    public String id;

    /**
     * 展示名。
     */
    public String name;

    /**
     * 作者（可选）。
     */
    public String author;

    /**
     * 发布日期（可选，ISO8601 或任意字符串）。
     */
    public String releaseDate;

    /**
     * Git 仓库地址（可选）。
     */
    public String repo;

    /**
     * 简介（可选）。
     */
    public String description;

    /**
     * 依赖插件 id 列表：只有依赖启用后，本插件才允许启用。
     */
    public List<String> dependsOn = new ArrayList<>();

    /**
     * 是否默认启用（可选，缺省 true）。
     */
    public Boolean enabledByDefault = true;
}
