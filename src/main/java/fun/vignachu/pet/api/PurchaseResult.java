package fun.vignachu.pet.api;

public final class PurchaseResult {
    public final boolean ok;
    public final String message;

    private PurchaseResult(boolean ok, String message) {
        this.ok = ok;
        this.message = message;
    }

    public static PurchaseResult ok(String message) {
        return new PurchaseResult(true, message == null ? "" : message);
    }

    public static PurchaseResult fail(String message) {
        return new PurchaseResult(false, message == null ? "" : message);
    }
}
