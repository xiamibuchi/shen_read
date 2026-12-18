# 项目结构与定位入口

本页用于按功能定位源码，不列构建产物和所有文件。模块登记以根目录 `settings.gradle.kts` 为准；新增模块或移动主要入口时更新本页。

## 顶层目录

```text
项目根目录/
├── AGENTS.md               开发约定与阅读入口
├── app/                    Android 应用入口、导航、依赖装配、集成与架构测试
├── feature/                各功能界面和 ViewModel
├── core/                   数据、领域逻辑、格式引擎和共享 UI
├── sync/work/              WorkManager 后台同步、下载、书源／内容订阅与追更任务
├── legacy/rhino/           旧版 Rhino 桥接，保持书源脚本兼容
├── web/                    React + TypeScript 局域网管理与阅读网页
├── pnpm-workspace.yaml     网页、代码编辑器和调试控制台的包清单
├── pnpm-lock.yaml          三个前端包共用的依赖锁
├── dictionaries/           三本最终词典的维护数据、说明和许可
├── branding/               品牌名称、应用图标及资源
├── tools/                  词库处理、数据检查和性能分析脚本
│   ├── testing/            设备、多端和性能验证工具
│   └── tests/              Python 工具测试
├── docs/                   功能设计、实现说明、研究与验收记录
├── build-logic/convention/ Gradle 约定插件
├── gradle/                 Wrapper 与 libs.versions.toml 版本目录
├── config/detekt/          静态检查配置与 baseline
├── third_party/            随仓库保存的第三方依赖
└── .github/workflows/      CI、词库构建等工作流
```

`tmp/`、各级 `build/`、`.gradle/`、`.kotlin/` 和 `node_modules/` 为临时文件、产物或缓存，常规定位时跳过。`.corpus/` 按数据任务需要读取。各 Android/JVM 模块根目录的 `gradle.lockfile` 是需要随依赖变更维护的锁文件，不是可清理的构建产物。

## Android 模块职责

| 模块 | 定位内容 |
| --- | --- |
| `feature:bookshelf` | 书架、分组、筛选、阅读历史和多选操作 |
| `feature:explore` | 发现分类与书单 |
| `feature:bookinfo` | 图书详情 |
| `feature:reader` | 阅读界面、翻页、在线正文翻译、标注与听书；`page/` 为文字排版，`aloud/` 为听书，`LocalComicReader` 和 `OnlineComicPageReader` 分别接入本地和在线漫画 |
| `feature:search` | 搜书界面 |
| `feature:source` | 书源管理、编辑、调试、规则／内容订阅、追更、二维码与备用解析设置 |
| `feature:replace` | 替换规则管理 |
| `feature:settings` | 设置页及局域网设备、配对、传输和接续设置 |
| `core:model` | 纯 Kotlin 图书、书源、设置等共享数据模型 |
| `core:contracts` | 跨模块接口契约 |
| `core:common` | 通用工具与基础能力 |
| `core:domain` | UseCase 与业务编排 |
| `core:data` | Repository 实现；`localbook/` 本地图书、`download/` 下载、`source/` 书源、`sync/` 同步 |
| `core:database` | Room 数据库、Entity、DAO 与 schema |
| `core:datastore` | 偏好与设置持久化；`ComicPageRulesStore` 保存漫画单书宽图默认和逐页例外 |
| `core:lan` | 局域网 HTTP 服务、配对、网页接口和网页资源打包 |
| `core:source-engine` | 书源解析与 JS 规则执行，含固定旧行为兼容性回归夹具 |
| `core:epub` | EPUB 解析、Readium / 系统 WebView 适配、搜索、选文与渲染缓存 |
| `core:pdf` | 通过系统 PdfRenderer 适配 PDF 页面渲染 |
| `core:mobi` | MOBI 格式适配 |
| `core:archive` | 压缩包格式适配 |
| `core:comic` | 漫画页面模型、阅读方向、布局、进度、预加载和 Webtoon 条带索引 |
| `core:designsystem` | 主题、字体及设计组件 |
| `core:ui` | 跨功能共享 UI、阅读设置表单与交互工具 |
| `core:editor` | CodeMirror 6 离线多语言编辑器、Compose 字段入口、文档分块通信与后台 JSON 诊断 |

模块源码一般位于 `src/main/kotlin/`，资源在 `src/main/res/` 或 `assets/`。本地单测在 `src/test/`，设备测试在 `src/androidTest/`。项目源码使用 `io.shenread.*` 包名，可先在模块内按类名搜索。

局域网设置入口为 `feature/settings/` 下的 `LanSettingsSection.kt`；设备排序与拖动在 `LanPeerList.kt`，传输记录在 `LanTransfersSection.kt`。

可选内置书源由 `app/build.gradle.kts` 的 `bundledSourcesFile` 参数打包，`core/data/` 的 `BundledSourceInstaller.kt` 在首次启动时安装。

## 按任务查阅

| 任务 | 优先源码 | 按需文档 |
| --- | --- | --- |
| 入口与导航 | `app/src/main/` | 本页及架构测试 |
| 书架刷新与阅读隔离 | `feature/bookshelf/`、`core/data/` | `BOOKSHELF_REFRESH_IMPLEMENTATION.md` |
| 书架全局多选、三态分组选择与跨文件夹拖动 | `feature/bookshelf/` 的 `ShelfSelectionUnit`、`ShelfTransferDrop`、`ShelfDragBooks`、`ShelfDragOverlay`、`ShelfFolderWindow`；`core/designsystem/` 的 `FlatSelectionControls` | `BOOKSHELF_SELECTION_DRAG.md` |
| 阅读位置、书签和搜索 | `feature/reader/`、`core/data/` | `READING_GUIDE.md` |
| 阅读性能与设备验收 | `feature/reader/`、`core/epub/`、`tools/testing/` | `READING_PERFORMANCE.md` |
| TXT 导入与分块 | `core/data/` 的 `localbook/`、`feature/reader/` | `TXT_IMPORT_DESIGN.md`、`READING_GUIDE.md` |
| 本地多文件与目录导入 | `feature/bookshelf/` 的 `ShelfFileActions`、`LocalImportScan`；`core/domain/` 的 `ImportLocalBookUseCase` | `LOCAL_BATCH_IMPORT.md` |
| EPUB 阅读与翻页 | `core/epub/`、`feature/reader/` | `EPUB_PAGE_TURN_ADAPTER.md`、`EPUB_CHUNKED_READING.md`、`EPUB_READING_EXPERIENCE.md` |
| 阅读面板与公共样式 | `feature/reader/`、`core/ui/`、`core/designsystem/` | `UI_STYLE.md`、`READING_GUIDE.md` |
| 漫画方向、双页、跨页与图像处理 | `core/comic/`；`core/ui/` 的 `ComicPageReaderHost`、`ComicContinuousReaderHost`；`feature/reader/` 的 `LocalComicReader`、`OnlineComicPageReader`；`tools/testing/run-comic-checks.ps1` | `COMIC_READING.md`、`COMIC_EMULATOR_TESTING.md` |
| 视频播放、选集与 XML 弹幕 | `feature/reader/` 的 `BodyReaderContent.kt`、`VideoChapterScreen.kt`、`VideoScreenState.kt`、`VideoGestures.kt`、`media/`、`danmaku/` | `MEDIA_PLAYBACK.md` |
| 统一播放、后台／迷你播放器、小窗与换源隔离 | `core/model/` 的 `MediaIdentity`、`PlaybackSession`；`core/data/` 的 `PlaybackCoordinator`、`BookAssetDownloads`；`feature/reader/` 的 `PlaybackComponents`、`PlaybackMiniPlayer`、`VideoWindowActions`、`media/`、`aloud/` | `MEDIA_PLAYBACK.md` |
| LRC 歌词、播放同步与时间偏移 | `core/model/` 的 `LrcLyrics`；`core/data/` 的 `MediaLyricsRepository`；`core/datastore/` 的 `LyricOffsetStore`；`feature/reader/` 的 `MediaLyrics`、`media/MediaLyricsViewModel` | `MEDIA_PLAYBACK.md` |
| 听书与精校 | `feature/reader/`、`core/data/` | `TTS_IMPLEMENTATION.md`、`READING_CORRECTION.md` |
| 书源与发现 | `feature/source/`、`feature/explore/`、`core/source-engine/` | `BOOKSOURCE-TYPES.md`、`BOOKSOURCE_MANAGEMENT.md`、`BRANCH_SOURCE_COMPATIBILITY.md` |
| 共享代码编辑器 | `core/editor/`；书源、订阅及替换规则的编辑入口 | `CODE_EDITOR.md` |
| source 方法、共享缓存与购买回调 | core/data/ 的 SourceScriptApi、SourceScriptState、BookRuleVariables、BookSourceActions；core/source-engine/ 的 RuntimeSourceObject、JsSourceCache；feature/bookinfo/ 的 BookSourceMenuActions | BRANCH_SOURCE_COMPATIBILITY.md |
| 资讯／网页订阅与网页桥 | `feature/source/` 的 `subscription/`；`core/data/` 的 `ContentSourceParser`、`ContentFeedParser`、`ContentSourceCodec`、`ContentOfflineAssets` 与网页桥 | `CONTENT_SUBSCRIPTION_WORKSPACE.md`、`BRANCH_SOURCE_COMPATIBILITY.md` |
| 书源外部跳转、加书与解压桥 | `app/` 的 `SourceNavigationHost`、`SourceNavigationViewModel`、`SourceExternalIntents`；`core/data/` 的 `SourceNavigationRequests`、`SourcePageArchives`；`core/archive/` 的 `ArchiveEngines` | `BRANCH_SOURCE_COMPATIBILITY.md`、`BRANCH_SOURCE_ONLINE_REGRESSION.md` |
| 下载与封面 | `core/data/`、`sync/work/`、各格式适配模块 | `DOWNLOAD_MANAGEMENT.md`、`LOCAL_PUBLICATION_COVERS.md` |
| 网址加书与 NAS／WebDAV 书库 | `feature/bookshelf/` 的 `library/`；`core/data/` 的 `remotelibrary/`、`RemoteLibraryRepository`、公共 `download/`；`sync/work/` 的队列适配 | `REMOTE_LIBRARY.md`、`DOWNLOAD_MANAGEMENT.md` |
| 图书导入、备份、恢复冲突与云同步 | `core/model/` 的 `WorkIdentity`；`core/domain/` 的 `BookIntakeCoordinator`、`localbook/`；`core/data/` 的 `ShelfRestoreTasks`、`BookReadingBackupRepository`、`sync/`；`core/ui/` 的恢复预览；`sync/work/` | `IMPORT_RESTORE_POLICY.md`、`book-backup-and-sync.md`、`cloud-progress-sync.md` |
| 书源备份 | `feature/source/`、`core/data/` | `source-backup-and-restore.md` |
| 局域网与网页阅读 | `core/lan/`、`web/src/`、`feature/settings/` | `LAN_WEB_READING_IMPLEMENTATION.md`、`../web/README.md` |
| 查词与词库发布 | `core/data/`、`dictionaries/`、`tools/` | `DICTIONARY_LOOKUP.md`、`../dictionaries/README.md` |

表中未带目录的文档均位于 `docs/`。相关文档可能包含阶段方案，修改时需与当前实现核对。

## 网页入口

- `web/src/App.tsx`：网页界面入口；`api.ts`：接口请求；`Pairing.tsx`：配对。
- `Bookshelf.tsx`、`Sources.tsx`、`Transfers.tsx`、`Devices.tsx`：管理界面。
- `Reader.tsx`、`EpubFrame.tsx`、`epub-frame/`：阅读与 EPUB 内容容器。
- `progress-store.ts`、`useWebProgress.ts`：进度队列与接续；`useEvents.ts`：变化通知。
- `style.css`：网页样式；`theme.generated.css`、`icons.generated.ts` 由 `web/theme.mjs` 从 Android 主题和图标生成。
- 构建脚本和测试命令见 `web/package.json`；统一安装、Android 打包与锁文件更新见 [开发环境](DEVELOPMENT.md)。输出至 `core/lan/build/generated/webAssets/lan-web`，不直接编辑产物。

## 快速定位示例

在仓库根目录执行，先缩小模块，再读取匹配位置：

```powershell
rg --files feature/reader/src/main -g '*Selection*'
rg -n 'class .*Repository|interface .*Repository' core/data/src/main core/contracts/src/main
rg -n 'include\(' settings.gradle.kts
```
