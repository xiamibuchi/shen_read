# 神羊阅读 · ShenRead 品牌资源

2026-11-10：按用户选择采用名称与候选图标 v1；本轮接入范围为文档及 Android 名称、图标资源。

## 名称

- 中文：**神羊阅读**。
- 英文：**ShenRead**，保持 S、R 大写。
- 并列名称：**神羊阅读 · ShenRead**。应用界面使用单一语言，当前 Android `app_name` 为「神羊阅读」。
- 与「神羊看图 · ShenView」组成神羊系列。

标语「把时间，留给阅读。」仍为备选，未写入应用资源。

## 图标

开放式羊角与暖白羊脸沿用系列轮廓，内部展开的书页负形表达阅读。主图标采用苔绿至深绿渐变，不在图标中加入文字。

| 文件 | 用途 |
| --- | --- |
| [app-icon.svg](app-icon.svg) | 主图标矢量源文件，512 × 512 |
| [app-icon-1024.png](app-icon-1024.png) | 1024 px 彩色 PNG |
| [app-icon-small.svg](app-icon-small.svg) | 32 坐标简化版 |
| [app-icon-32.png](app-icon-32.png) | 32 px PNG |
| [mark-monochrome.svg](mark-monochrome.svg) | 透明底深绿单色标志 |
| [mark-monochrome.png](mark-monochrome.png) | 透明底单色 PNG |

配色：苔绿 `#527563`、深绿 `#294B43`、暖白 `#FFF8E9`；小尺寸纯色底 `#36594C`。这些颜色用于品牌图形，不直接决定应用界面主题或阅读背景。

## Android 资源

- [`strings.xml`](../app/src/main/res/values/strings.xml)：应用显示名称。
- [`ic_launcher.xml`](../app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml)：现有自适应图标入口，保留 foreground／background／monochrome 层。
- [`ic_launcher_foreground.xml`](../app/src/main/res/drawable/ic_launcher_foreground.xml)：羊角与书页的矢量前景，单色主题图标复用其透明轮廓。
- [`ic_launcher_background.xml`](../app/src/main/res/drawable/ic_launcher_background.xml)：不预设圆角的渐变背景，裁切形状交给桌面。
- [`colors.xml`](../app/src/main/res/values/colors.xml)：图标渐变起始色。

前景由 512 坐标源稿居中放入 768 坐标画布：原图形的 `scale(1.2)` 保持不变，平移由 `-51.2` 调整为 `76.8`。这样给 Android 自适应图标的遮罩和动效留出外围空间。

已通过 `:app:processDebugResources` 的资源编译与链接检查；本次未执行设备桌面视觉验收。

## 导出与维护

SVG 为品牌源稿，PNG 使用 ImageMagick 导出。在仓库根目录执行：

```powershell
magick -background none branding/app-icon.svg -resize 1024x1024 branding/app-icon-1024.png
magick -background none branding/app-icon-small.svg branding/app-icon-32.png
magick -background none branding/mark-monochrome.svg branding/mark-monochrome.png
```

修改图形时同步更新 Android VectorDrawable，并检查自适应遮罩及单色主题图标；Android 不直接加载 SVG。

## 来源与范围

羊角／羊脸轮廓参考用户指定的 [ShenView 主图标](https://github.com/xiamibuchi/shen_view/blob/main/branding/app-icon.svg)及[品牌规范](https://github.com/xiamibuchi/shen_view/blob/main/branding/README.md)。阅读版修改内部负形、配色与小尺寸细节；现行品牌文件以本目录为准。

本轮不变更功能代码、包名、模块名、内部类名、主题样式标识、备份协议、深链、云端路径或签名。未修改共享设计仓库的 token。
