# PDF 文本搜索后端准入记录

日期：2026-11-09。本文记录曾使用的 PdfiumAndroidKt 2.0.3 文本后端。当前版本已移除该依赖，PDF 页面继续由系统 PdfRenderer 渲染。历史设备验收只适用于当时版本，不能代替当前真机验证。

## 选择与替换边界

系统基础 PdfRenderer 可以覆盖应用最低 API 31 的页面渲染，但不能据此假设所有 API 31 设备都有新版 PDF 文本 API。此次增加成熟 PDFium 引擎的 Android 绑定，限于 core:pdf 自有 PdfTextEngine／PdfTextSession 接口；上层只接收原生字符范围、摘要及归一化矩形，不保存 PDFium 句柄、SDK JSON 或 Kotlin 绑定类型。

现有页面渲染、原件哈希、页 ID 与已保存的 pdf-page-v1 坐标不变。更换文本引擎只需替换 PdfTextEngine 实现；搜索结果的引擎字符索引不等于 UTF-16 摘要索引，不混入普通文字阅读偏移。

## 活跃度与许可

通过 Cindy GitHub 插件读取的仓库元数据：105 stars，未归档，最近 push 为 2026-07-26；updated_at 为 2026-10-24，不将 star／页面更新时间冒称代码维护。它仍是低星绑定候选，不能称作高社区验证的完整阅读器。成熟度主要来自 PDFium，引擎与绑定维护风险分别评估。采用固定稳定 2.0.3，不将 Maven metadata 的 alpha release 字段当作稳定版。

| 项目 | 实际核对 |
|---|---|
| Android 绑定 | 固定 tag 源码头与发布 POM 为 Apache-2.0；原版根 LICENSE 同时含 PDFium BSD 条款 |
| AAR minSdk | core 的真实 AndroidManifest.xml 为 24；应用仍为 31。API 31 与 API 36 的 x86_64 模拟器均已通过 7 项真实 native／渲染设备测试；应用合并清单与 APK 检查见实施记录 |
| native ABI | core AAR 含 arm64-v8a、x86_64 及另两种 ABI；项目仍只打包前两种 |
| ELF 16 KiB | 已直接读 arm64-v8a／x86_64 的 libpdfium.so 与 libpdfiumandroid.so ELF program headers，四个文件各 PT_LOAD alignment 均为 16384；APK ZIP 对齐和真实加载另验 |
| 传递依赖 | 绑定 POM 引入 pdfiumandroid-api／core 2.0.3、Kotlin stdlib 2.4.10、Guava 33.6.0-android；最终解析版本由项目依赖解析决定 |

## 随包通知与证据边界

引入该依赖时，core:pdf assets/licenses 曾保存绑定原版 LICENSE、Apache-2.0 全文、PDFium 自身 LICENSE 与 NOTICE-PDF-SEARCH.txt。不能把绑定 Apache 许可误写为整个 native 引擎及依赖均为 Apache。

固定 tag 的完整 Git tree 只有根 LICENSE，实际 AAR 未附聚合第三方 NOTICE，也未标明 PDFium 预编译库精确源码 commit／全部构建开关。为避免只附 PDFium BSD 而遗漏已知依赖，本批额外收集 PDFium 官方 Gitiles 固定快照 6688c576fd851f4159c6fae39396da50939de110 及其 DEPS 固定版本的保守通知超集：FreeType FTL、IJG／libjpeg-turbo、ICU／Unicode、lcms、OpenJPEG、LibTIFF、AGG、bigint、libpng、zlib、Brotli、Skia、Abseil、LLVM 运行时等；逐份保留原文、来源与 SHA-256。FreeType 和 IJG 的二进制分发致谢单独写入 NOTICE。

这不是预编译引擎的精确 BOM，也不证明预编译库由该补充快照构建。若发行审核要求精确 native 来源／依赖清单，应向上游取得对应记录，或改用带完整可追溯构建及通知的 PDFium 产物；不能从功能测试或补充超集推导已经完成精确溯源。

## 搜索与资源预算

### Release 混淆边界

固定 core AAR 的 consumer proguard 文件为空。源码 JNI_OnLoad 无条件按名字注册六个 Native 类，并查找 PdfiumNativeSourceBridge 的 buffer／read；默认 native 方法规则不能防止未直接调用的类被裁剪。core:pdf 通过自己的 consumer-rules.pro 保留这六类及方法描述符类型、桥接字段／方法、native 错误路径的 PdfPasswordException(String)。未使用 SDK 保存能力；今后启用 saveAsCopy 须另核对 PdfWriteCallback.WriteBlock 和实现类的保留规则。规则须随绑定版本重新核对。

### 扫描预算

同一 native 会话串行访问，单次只打开一页及其文字页；find、文字页、页和文档均按所有权关闭，取消检查在开页前、计数字符后、逐命中及逐区域执行。原生调用本身不能中途抢占，取消于下一检查点生效，不保证硬实时。

每页上限 1,000,000 原生字符，搜索词至多 128 个 UTF-16 单元，每页结果至多 500 个、每个命中区域至多 256 个。实际摘要读取限制为命中 512 个原生字符和前后各 48 字，过长命中明确失败；按原生索引分别提取前文、命中、后文后重新计算 UTF-16 高亮范围。仅提供字面词及大小写选择，不新增正则、OCR、DRM 或密码解密。

本版查询明确限制为 Unicode BMP；含 surrogate（部分罕见汉字、表情等非 BMP 字符或不完整代理项）的查询在打开 native 页前明确报错，不返回虚假的“0 个结果”。控制 CMap 的设备测试发现当前 native 查找无法命中 supplementary 字符，不能宣称支持全部 Unicode；未来增强须验证后端 uint32 字符与 UTF-16 映射能力。

另一个实际样本发现：两个 API 的 Android Canvas 默认字体导出中，字符串“中文搜索”的文字层被提取为“中⽂搜索”，其中“⽂”为 U+2F42，而原“文”为 U+6587。文字层并未完全缺失，差异在字体 ToUnicode 兼容字映射。本批增加自有小组件，仅对康熙部首 U+2F00..2FD5 与 CJK 兼容字 U+F900..FAFF 预计算 NFKC 单字到单 BMP 字的等价映射。查询涉及别名或对应正文汉字时，把该页的原生字符逐字读取并等长折叠，再按字面／大小写选项匹配。原字面与兼容字在同一遍搜索中返回，不仅在原生结果为空时补搜。

不做多字扩展，不折叠全角、圈字、拉丁连字或所有 Unicode；因此原生索引仍一一对应。候选命中还需重提取选区并再次做同范围折叠比较，避免绑定 GetUnicode 截短 uint32 时产生私用字符误命中。区域和摘要继续用原生范围读取。中文准入同时保留显式 ToUnicode 控制 PDF 和真实 Canvas 导出的兼容字样本，验证同页混用、大小写、限额、原生范围与区域；非 BMP 则验证明确错误后仍可正常搜索中文。

兼容路径每 256 个原生字符检查取消，最多读取一页 1,000,000 字；CharArray 加 String 的瞬时文本预算约 4 MiB，之后只保留至多 500 个有界摘要及区域。逐字 JNI 调用有额外成本，不是中文全文持久索引；其他查询继续走成熟引擎的 native find。大页性能及旧设备耗时需单独测量，不能从内存上限推导交互流畅。

矩形调用 PDFium 的页面到设备坐标变换，包含页面裁剪和固有旋转，再归一化到左上原点。设备测试以带 CropBox／Rotate 90 的真实 PDF，把结果区域映射回既有系统栅格并检查实际黑字像素，避免仅凭 API 命名假设坐标对齐。

来源：[固定版本源码与许可证](https://github.com/johngray1965/PdfiumAndroidKt/tree/2.0.3)、[官方 Maven POM](https://repo.maven.apache.org/maven2/io/legere/pdfiumandroid/2.0.3/pdfiumandroid-2.0.3.pom)、[native AAR](https://repo.maven.apache.org/maven2/io/legere/pdfiumandroid-core/2.0.3/pdfiumandroid-core-2.0.3.aar)、[PDFium 补充通知快照](https://pdfium.googlesource.com/pdfium/+/6688c576fd851f4159c6fae39396da50939de110/)。
