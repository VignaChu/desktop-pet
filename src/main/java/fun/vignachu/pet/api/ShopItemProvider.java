package fun.vignachu.pet.api;

import java.util.List;

/**
 * 商店扩展点：其它插件实现并在 onEnable 时注册到 PetContext。
 *
 * WorkPlugin（或其它商店 UI 插件）会聚合所有 provider 的商品并展示。
 */
public interface ShopItemProvider {
    /**
     * 提供者的稳定 id（建议用插件 id）。
     */
    String getProviderId();

    /**
     * 返回当前可售商品列表。
     */
    List<ShopItem> getItems(PetContext context, EconomyService economy);

    /**
     * 执行购买逻辑。
     *
     * 约定：实现方需要自行调用 economy.spendMoney(...) 扣费，或在失败时不扣费。
     */
    PurchaseResult purchase(String itemId, PetContext context, EconomyService economy);
}
