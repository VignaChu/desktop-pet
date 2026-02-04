package fun.vignachu.pet.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

/**
 * 这个类对应 skin.json 的完整结构。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class SkinData {

    private Map<String, String> meta;
    private GlobalConfig global;
    private Map<String, ActionConfig> actions;

    // --- Getters & Setters ---

    public Map<String, String> getMeta() { return meta; }
    public void setMeta(Map<String, String> meta) { this.meta = meta; }

    public GlobalConfig getGlobal() { return global; }
    public void setGlobal(GlobalConfig global) { this.global = global; }

    public Map<String, ActionConfig> getActions() { return actions; }
    public void setActions(Map<String, ActionConfig> actions) { this.actions = actions; }

    // ==========================================
    // 内部类定义
    // ==========================================

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class GlobalConfig {
        private double scale = 1.0;
        @JsonProperty("default_speed")
        private double defaultSpeed = 0.2;
        private BehaviorConfig behavior;

        public double getScale() { return scale; }
        public void setScale(double scale) { this.scale = scale; }
        public double getDefaultSpeed() { return defaultSpeed; }
        public void setDefaultSpeed(double defaultSpeed) { this.defaultSpeed = defaultSpeed; }
        public BehaviorConfig getBehavior() { return behavior; }
        public void setBehavior(BehaviorConfig behavior) { this.behavior = behavior; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class BehaviorConfig {
        @JsonProperty("walk_speed_pixel")
        private double walkSpeedPixel = 1.0;
        @JsonProperty("idle_to_walk_prob")
        private double idleToWalkProb = 0.3;
        @JsonProperty("walk_to_idle_prob")
        private double walkToIdleProb = 0.4;

        public double getWalkSpeedPixel() { return walkSpeedPixel; }
        public void setWalkSpeedPixel(double walkSpeedPixel) { this.walkSpeedPixel = walkSpeedPixel; }
        public double getIdleToWalkProb() { return idleToWalkProb; }
        public void setIdleToWalkProb(double idleToWalkProb) { this.idleToWalkProb = idleToWalkProb; }
        public double getWalkToIdleProb() { return walkToIdleProb; }
        public void setWalkToIdleProb(double walkToIdleProb) { this.walkToIdleProb = walkToIdleProb; }
    }

    /**
     * 对应 "actions" 里的具体动作配置
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ActionConfig {
        @JsonProperty("img_prefix")
        private String imgPrefix;

        // ✅ 新增：动作说明字段 (解决你的报错)
        private String description;

        private double speed = 0.2;
        private String sound;
        private List<String> texts;
        private LogicConfig logic;

        // Getters & Setters

        // ✅ 新增：Getter 和 Setter
        public String getDescription() { return description; }
        public void setDescription(String description) { this.description = description; }

        public String getImgPrefix() { return imgPrefix; }
        public void setImgPrefix(String imgPrefix) { this.imgPrefix = imgPrefix; }

        public double getSpeed() { return speed; }
        public void setSpeed(double speed) { this.speed = speed; }

        public String getSound() { return sound; }
        public void setSound(String sound) { this.sound = sound; }

        public List<String> getTexts() { return texts; }
        public void setTexts(List<String> texts) { this.texts = texts; }

        public LogicConfig getLogic() { return logic; }
        public void setLogic(LogicConfig logic) { this.logic = logic; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class LogicConfig {
        private String type;
        private double interval = 5.0;
        private double probability = 1.0;
        @JsonProperty("initial_delay")
        private double initialDelay = 0.0;

        public String getType() { return type; }
        public void setType(String type) { this.type = type; }
        public double getInterval() { return interval; }
        public void setInterval(double interval) { this.interval = interval; }
        public double getProbability() { return probability; }
        public void setProbability(double probability) { this.probability = probability; }
        public double getInitialDelay() { return initialDelay; }
        public void setInitialDelay(double initialDelay) { this.initialDelay = initialDelay; }
    }
}