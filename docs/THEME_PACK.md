# 应用主题（Theme Pack）API 规范

> 版本：1  
> 适用范围：Android 端“应用主题”模块  
> 用户可见名称统一为“应用主题”；代码和文件内部仍使用 `ThemePack` / `theme` 命名。

---

## 1. 概述

一个应用主题是一个 **zip 包**，用于替换应用页面的：

- 默认主题色（`themeColor`）
- 日间背景（纯色或图片）
- 夜间背景（纯色或图片）
- 日间/夜间图片是否模糊

主题包不包含代码，不允许自定义布局、字体、组件结构或系统岛/悬浮窗样式。

---

## 2. 包结构

zip 根目录必须包含 `theme.json`，图片放在根目录或相对子目录：

```text
my-theme.zip
├── theme.json
├── day.jpg
└── night.jpg
```

也允许：

```text
my-theme.zip
├── theme.json
└── images/
    ├── day.webp
    └── night.webp
```

`theme.json` 中的图片路径相对于 zip 根目录。

---

## 3. theme.json 示例

```json
{
  "id": "sakura",
  "name": "樱",
  "themeColor": "#D94F70FF",

  "day": {
    "fill": "#FFF7F9FF",
    "image": "day.jpg",
    "blur": false
  },

  "night": {
    "fill": "#171214FF",
    "image": "night.jpg",
    "blur": true
  }
}
```

`id` 可省略；省略时应用会生成一个 `pack-<时间戳>` 的内部 id。`image` 也可省略，此时只用 `fill` 纯色。

---

## 4. 字段定义

### 4.1 顶层

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `id` | string | 否 | 主题包内部 id；建议只使用字母、数字、`.`、`_`、`-`，应用会把其他字符替换为 `_`；不能是保留值 `default`；重复导入同 id 会覆盖旧主题 |
| `name` | string | 是 | 显示名称，如“樱”“默认”；缺失时回退为“未命名主题” |
| `themeColor` | RGBA | 是 | 默认主题色；缺失或非法时回退为 `#0A59F7FF` |
| `day` | object | 是 | 日间背景 |
| `night` | object | 是 | 夜间背景 |

### 4.2 day / night

| 字段 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `fill` | RGBA | 是 | 日间 `#FFFFFFFF`，夜间 `#242424FF` | 背景填充色；有图片时作为图片底下的兜底色 |
| `image` | string | 否 | 无 | 相对 zip 根目录的图片路径，如 `day.jpg`、`images/day.webp` |
| `blur` | boolean | 否 | `false` | 只对图片生效；没有图片时忽略 |

---

## 5. 颜色格式

颜色统一使用 **RGBA**：

```text
#RRGGBBAA
```

- 6 位写法 `#RRGGBB` 也接受，自动补 `FF` alpha
- 8 位写法按 RGBA 解释，例如：
  - `#FF0000FF` = 不透明红色
  - `#FF000080` = 半透明红色
  - `#00000000` = 完全透明
- 颜色值非法时回退到字段默认值

---

## 6. 图片规则

- 支持格式：`.jpg`、`.jpeg`、`.png`、`.webp`
- 不支持 SVG、GIF、动画图片
- 建议尺寸不超过 4096×4096，单张不超过 4MB
- 导入时实际限制：
  - 单文件最大 8MB
  - zip 总大小最大 32MB
  - 最多 32 个文件
- 图片使用 `ContentScale.Crop` 铺满页面
- 图片加载失败时回退到 `fill` 纯色
- `blur: true` 时图片使用 16dp 模糊

---

## 7. zip 导入限制

导入时会拒绝：

- 缺少根目录 `theme.json`
- `theme.json` 解析失败
- 非 `theme.json` 且不是允许图片的文件
- 绝对路径、包含 `..` 的路径、越出解压目录的路径
- 文件数量超过 32
- 单文件超过 8MB 或总大小超过 32MB
- `id` 为保留值 `default`

导入成功后，主题包会保存到：

```text
应用私有目录/files/themes/<id>/
```

同 id 的主题包再次导入会覆盖原主题。

---

## 8. 选择和导入界面

设置页 → **主题** → **应用主题**：

- 点击“应用主题”展开下拉列表
- 下拉列表列出内置默认主题包和已导入主题包
- 下拉列表最后一项是 **“导入应用主题”**
- 点击导入后选择 zip 文件
- 导入成功后自动刷新列表并选中新主题
- 失败时通过 Toast 显示失败原因
- 当前选中的主题包 id 保存在 `islandsync_ui` 偏好设置中

内置默认主题包位于：

```text
app/src/main/assets/themes/default/theme.json
```

当前默认值：

```json
{
  "name": "默认",
  "themeColor": "#0A59F7FF",
  "day": { "fill": "#FFFFFFFF", "blur": false },
  "night": { "fill": "#242424FF", "blur": false }
}
```

---

## 9. 应用范围

主题包影响：

- 应用页面底层背景填充或图片
- Miuix 的默认主题色
- Material 的默认主题色（Material 里用户单独选择的“主题颜色”优先于主题包的 `themeColor`）
- 主题包背景图片的日/夜切换和模糊

主题包不影响：

- 在线、警告、错误等状态标识色（固定）
- 自绘胶囊/悬浮窗的深色样式
- 系统岛、通知栏、系统媒体控件
- 字体、布局、组件结构
- 应用图标

---

## 10. 错误信息

导入失败时可能看到：

- `无法读取文件`
- `应用主题文件过多`
- `应用主题包含非法路径`
- `应用主题包含不支持的文件：xxx`
- `应用主题过大`
- `缺少 theme.json`
- `theme.json 格式错误`
- `应用主题 id 不能是 default`

---

## 11. 版本与兼容

- 当前规范版本为 1
- 应用当前忽略未知 JSON 字段
- 后续如果增加字段或改变语义，会更新本文档并保留旧主题包的兼容读取
