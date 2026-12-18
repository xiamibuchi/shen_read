# 本地图书引擎、依赖与许可

项目优先复用成熟解析和渲染引擎，并通过自有适配层隔离第三方类型；版本以 `gradle/libs.versions.toml` 和实际依赖解析为准。更换依赖时需验证许可、来源、最低系统版本、打包 ABI、位置恢复和代表性设备样本，历史验收不能代替当前检查。

| 功能 | 适配与来源 | 随包许可与边界 |
| --- | --- | --- |
| EPUB | `core:epub` 封装 [Readium Kotlin Toolkit](https://github.com/readium/kotlin-toolkit) | BSD-3-Clause；见 `app/src/main/assets/licenses/readium-3.4.0-BSD-3-Clause.txt` 和 `NOTICE-readium.txt`。 |
| PDF 页面 | `core:pdf` 使用系统 PdfRenderer | 负责 PDF 和 AZW4 内嵌 PDF 的页面渲染。 |
| 图片 | ZoomImage / Coil，经项目 UI 适配 | ZoomImage Apache-2.0；见 `app/src/main/assets/licenses/zoomimage-1.7.0-Apache-2.0.txt` 和 `NOTICE-zoomimage.txt`。 |
| MOBI | `core:mobi` 使用 Readest 维护的 [Foliate mobi.js 固定源码](https://github.com/readest/foliate-js/blob/b34a0aa63163d19cd13e2ecd19b678394c32fee5/mobi.js) | 使用 MIT 模块；原版许可在 `core/mobi/src/main/assets/mobi/vendor/LICENSE`，应用通知在 `app/src/main/assets/licenses/NOTICE-foliate-mobi.txt`。未复制 Readest AGPL 应用代码。 |
| RAR、7z | `core:archive` 使用 libarchive Android 绑定；ZIP 使用系统后端 | 绑定、libarchive 及 native 依赖的版本、来源与原文通知见 `core/archive/src/main/assets/licenses/NOTICE-libarchive.txt` 及同目录许可文件。 |

MOBI 的 AZW4 Print Replica 辅助组件提取内嵌 PDF，格式参考 [KindleUnpack](https://github.com/kevinhendricks/KindleUnpack/blob/bf0ca6ece4e73494625e7950be3e259b6260774c/lib/kindleunpack.py)，未将其 GPL 实现作为生产依赖。项目决定不接入 KFX 或 GPL KFX 引擎。具体文件支持范围见 [本地图书格式](LOCAL_FORMAT_SUPPORT.md)。

引擎实现类型应留在 `core:epub`、`core:pdf`、`core:mobi` 和 `core:archive`；图书身份、应用坐标、书签和备份不依赖 SDK 对象。许可说明应与最终分发文件及其传递依赖一起复核，不能以本页的概述代替原文通知。
