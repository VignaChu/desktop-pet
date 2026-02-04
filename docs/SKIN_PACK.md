# DesktopPet 皮肤包格式说明

本文档说明皮肤包（Skin Pack）的目录结构、skin.json 格式与图片命名规则。

---

## 1. 皮肤包目录结构

皮肤放在程序目录的 skins 目录下：

```
skins/<skinName>/
  skin.json
  img/
    idle_0.png
    idle_1.png
    walk_0.png
    walk_1.png
```

`<skinName>` 是皮肤文件夹名（也会作为皮肤 ID 使用）。

---

## 2. skin.json 结构

skin.json 对应的模型见 `SkinData`，结构如下：

```json
{
  "meta": {
    "name": "皮肤名称",
    "author": "作者",
    "desc": "简介"
  },
  "global": {
    "scale": 1.0,
    "default_speed": 0.2,
    "behavior": {
      "walk_speed_pixel": 1.0,
      "idle_to_walk_prob": 0.3,
      "walk_to_idle_prob": 0.4
    }
  },
  "actions": {
    "IDLE": {
      "img_prefix": "idle_",
      "description": "待机动作",
      "speed": 0.2,
      "sound": "",
      "texts": ["你好！", "今天也要加油。"],
      "logic": {
        "type": "loop",
        "interval": 5.0,
        "probability": 1.0,
        "initial_delay": 0.0
      }
    },
    "WALK": {
      "img_prefix": "walk_",
      "description": "行走动作",
      "speed": 0.15,
      "sound": "",
      "texts": [],
      "logic": {
        "type": "loop",
        "interval": 3.0,
        "probability": 1.0,
        "initial_delay": 0.0
      }
    }
  }
}
```

### 字段说明

- `meta`：展示用元信息。
  - `name`：皮肤名称
  - `author`：作者
  - `desc`：简介

- `global`：全局参数。
  - `scale`：缩放倍数
  - `default_speed`：动作默认速度
  - `behavior`：走动行为参数
    - `walk_speed_pixel`：走动速度（像素/帧）
    - `idle_to_walk_prob`：从待机到走动的概率
    - `walk_to_idle_prob`：从走动到待机的概率

- `actions`：动作字典，key 为动作名（如 `IDLE`/`WALK`）。
  - `img_prefix`：动作图片前缀（对应 img 文件名）
  - `description`：动作说明
  - `speed`：动作播放速度（秒/帧）
  - `sound`：可选音效文件名（预留字段）
  - `texts`：动作时可能说的话
  - `logic`：触发逻辑
    - `type`：逻辑类型（如 loop）
    - `interval`：间隔秒数
    - `probability`：触发概率（0~1）
    - `initial_delay`：首次延迟

---

## 3. 图片命名规则

图片文件必须放在 `img/` 目录，命名规则：

```
<img_prefix><index>.png
```

例如：

```
idle_0.png
idle_1.png
idle_2.png
walk_0.png
walk_1.png
```

- 系统会按 **数字后缀** 排序加载帧：`prefix0.png`、`prefix1.png`、`prefix2.png`...
- 建议从 0 开始编号，连续递增。

---

## 4. 皮肤包 zip 格式

皮肤 zip 用于拖拽安装。zip 内需要包含 **顶层文件夹**：

```
MySkin.zip
  └─ MySkin/
     ├─ skin.json
     └─ img/
         ├─ idle_0.png
         └─ walk_0.png
```

安装方式：拖拽 zip 到控制台首页的“安装区”。

---

## 5. 常见问题

- **显示空白/不动**：检查 `img_prefix` 是否匹配图片命名。
- **动作不触发**：确认 `logic.probability` 与 `interval` 是否过小/过大。
- **图片加载慢**：图片尺寸过大时建议下采样或减小帧数。
