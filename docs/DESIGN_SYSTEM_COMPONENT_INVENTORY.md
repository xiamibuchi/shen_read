# Shen DesignSystem 组件盘点

## 目的

`core:designsystem` 是 Android UI 的唯一基础组件入口。业务模块应依赖 Shen 组件和 Shen 主题令牌，Material 3、Compose Unstyled 或自绘实现只出现在设计系统内部。

这份盘点记录当前封装状态和后续收口顺序。它只描述边界，不改变现有视觉和交互行为。

## 当前目录与职责

| 文件 | 当前职责 | 状态 |
| --- | --- | --- |
| `FlatButtons.kt` | Button、FilledTonalButton、OutlinedButton、TextButton | 已封装。颜色和焦点边框来自 ShenTheme |
| `FlatTextField.kt` | OutlinedTextField | 颜色由 ShenTheme 统一提供 |
| `FilledTextField.kt` | 填充式文本输入 | 背景色参数使用 Compose `Color` |
| `FlatSelectionControls.kt` | Checkbox、TriStateCheckbox、RadioButton、Switch | 已封装。Checkbox 部分为自绘实现，其他控件仍使用 Material 实现 |
| `FlatSlider.kt` | Slider | 通过 `SliderVariant` 选择配色，滑块状态由组件管理 |
| `FlatPanels.kt` | Card、FilterChip | 卡片使用 Compose `Color` 指定容器背景，筛选标签使用 ShenTheme 配色 |
| `FlatDropdownMenu.kt`、`ShenDropdownMenuItem.kt` | DropdownMenu 和菜单项 | 共用菜单和菜单项入口 |
| `ShenDialog.kt` | 通用提示对话框 | 转发 Material 默认样式与对话框行为 |
| `ShenIcon.kt`、`ShenIconButton.kt` | 图标和图标按钮 | 图标支持现有矢量资源，按钮沿用 Material 交互 |
| `ShenProgress.kt`、`StableLinearProgress.kt` | 线性和圆形进度，预留高度的加载条 | 下载任务保留连续轨道样式 |
| `ShenPageTopBar.kt` | 页面顶栏 | `ShenTopAppBar` 接收标题、导航和操作插槽，`ShenPageTopBar` 提供返回或关闭按钮 |
| `ShenPageTabs.kt` | 页面页签 | `ShenPageTabs` 支持跟随页面滑动和紧凑布局，`ShenTabs` 用于等宽页签 |
| `EdgeToEdgeSheet.kt`、`ShenSheet.kt` | 边到边 Sheet | 自定义 Sheet 状态的调用仍走 `EdgeToEdgeSheet` |
| `FilterMenu.kt`、`MoreMenu.kt` | 筛选和更多操作模式 | 属于业务模式组件，不作为基础控件替代品 |
| `ShenSearchField.kt` | 普通搜索和带关闭按钮的紧凑搜索 | 书架使用紧凑搜索 |
| `ShenInlineTextField.kt` | 单行就地编辑 | 书架文件夹名称保留选区和输入法完成动作 |

## 目标基础组件 API

公共名称建议统一使用 `Shen` 前缀。现有短名称可以保留一段迁移期，新增代码不再使用短名称。

### 基础控件

- `ShenButton`
- `ShenFilledTonalButton`
- `ShenOutlinedButton`
- `ShenTextButton`
- `ShenTextField`
- `ShenFilledTextField`
- `ShenCheckbox`
- `ShenTriStateCheckbox`
- `ShenRadioButton`
- `ShenSwitch`
- `ShenSlider`
- `ShenCard`
- `ShenFilterChip`
- `ShenIconButton`

### 容器和导航控件

- `ShenTopAppBar`
- `ShenDropdownMenu`
- `ShenDropdownMenuItem`
- `ShenDialog`
- `ShenSheet`
- `ShenTabs`
- `ShenTab`
- `ShenLinearProgress`
- `ShenCircularProgress`

### 模式组件

- `ShenSearchField`
- `ShenInlineTextField`
- `ShenPageTopBar`
- `FilterMenu`
- `MoreMenu`
- 阅读器工具栏和阅读设置控件

模式组件可以组合基础组件，但基础组件不应反向依赖 feature 语义。

## 基础组件参数边界

按钮、输入框、选择控件和滑块的 Material 3 配色与状态类型由组件内部管理。组件调用方使用现有按钮函数选择样式，书架封面使用 `CheckboxVariant.OnCover`，阅读亮度使用 `SliderVariant.Emphasized` 与 `Muted` 区分手动调整和跟随系统。

阅读工具栏、选文菜单与词典弹窗可以用 Compose `Color` 指定文字按钮前景。卡片已经使用 Compose `Color` 指定背景。通用参数继续使用 Compose 的 `Modifier`、`Shape`、`MutableInteractionSource` 和内容插槽。

## 绕过设计系统的位置

PDF 适配层 `PdfPageSurface.kt` 的内部加载和重试独立实现，适配层保持现有依赖。

## 第一阶段进展

- 应用和业务模块的 Material 对话框、菜单项、图标和进度条已迁到设计系统，架构测试约束这些入口。
- 已新增 `ShenSheet`，作为现有边到边 Sheet 的稳定入口。带有自定义 `SheetState` 的调用暂时保留在现有适配器上，待 API 边界确定后迁移。
- `shenClickable` 统一点击语义和按压反馈。

## 交互反馈边界

主题中的 `LocalRippleConfiguration` 可以关闭 Material 3 组件的 Ripple。它不是所有点击反馈的统一抽象，Foundation 的 `Modifier.clickable` 和 `triStateToggleable` 仍可能使用自己的 indication。

设计系统应提供统一的点击入口，至少覆盖以下行为：

- 点击和长按语义
- 最小触摸区域
- 按下颜色或按下层
- 焦点边框
- Ripple 或替代性的点击指示器
- `Role`、`onClickLabel` 和测试语义

以后切换 Ripple、自绘按下层或 Compose Unstyled 时，只修改设计系统内部。

## 推荐迁移顺序

1. 先补齐 `ShenDialog`、`ShenDropdownMenuItem`、`ShenSheet` 和统一点击反馈。
2. 已收口 Button、TextField、Selection、Slider 和 Card 的 Material 配色参数。
3. 已迁移书源验证、发现和设置顶栏，书源登录和阅读快设页签，以及阅读设置中的筛选标签。筛选标签沿用设计系统现有的 `FilterChip` 入口。
4. 为设计系统增加组件展示页和基础语义测试。
5. 再评估 Compose Unstyled。它可以作为实现层替代 Material 3，不应直接进入 feature API。

## 约束

- 不在 feature 中新增 Material 基础控件的直接 import。
- 不为了隔离实现复制整套 Compose API。
- 不把阅读器专用控件塞进通用基础层。
- 不在本次整理阶段改变颜色、圆角、间距和触摸反馈的既定表现。
