package fun.vignachu.pet.api;

/**
 * 商店商品描述（纯数据）。
 *
 * 约定：
 * - providerId: 建议用插件 id
 * - id: 必须在 provider 内唯一（稳定 id）
 * - name/price: 展示与结算所需（必填）
 * - icon/description: 可选，用于更美观的 UI 展示
 */
public final class ShopItem {
    public final String providerId;
    public final String id;
    public final String name;
    /**
     * 可选图标：推荐用 emoji（例如 🍞/☕），也可为空。
     */
    public final String icon;
    public final double price;
    public final String description;

    /**
     * 兼容构造：旧插件只传 name/price/description。
     */
    public ShopItem(String providerId, String id, String name, double price, String description) {
        this(providerId, id, name, "", price, description);
    }

    public ShopItem(String providerId, String id, String name, String icon, double price, String description) {
        this.providerId = providerId == null ? "" : providerId;
        this.id = id == null ? "" : id;
        this.name = name == null ? "" : name;
        this.icon = icon == null ? "" : icon;
        this.price = price;
        this.description = description == null ? "" : description;
    }

    public String fullId() {
        return providerId + ":" + id;
    }
}
