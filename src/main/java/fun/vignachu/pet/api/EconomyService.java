package fun.vignachu.pet.api;

/**
 * 货币/钱包接口：用于其它插件发放奖励、扣费、查询余额。
 *
 * 约定：余额单位由实现决定（通常是“金币/美元”等）。
 */
public interface EconomyService {
    /**
     * 获取某个桌宠（或存档分区）的余额。
     */
    double getBalance(String petKey);

    /**
     * 增加余额。
     */
    void addMoney(String petKey, double amount, String reason);

    /**
     * 尝试扣费。
     *
     * @return true 表示扣费成功；false 表示余额不足/扣费失败
     */
    boolean spendMoney(String petKey, double amount, String reason);

    /**
     * 返回货币符号（例如 "$" 或 "¥"），仅用于 UI 展示。
     */
    default String getCurrencySymbol() {
        return "$";
    }
}
