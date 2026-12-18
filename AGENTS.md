# 神羊阅读开发导引

Android 阅读器，项目名 `shen_view`，产品名「神羊阅读」，英文名 ShenRead。项目源码使用 `io.shenread.*` 包名。

## 先定位，再读取

- 目录与功能入口见 [项目结构](docs/PROJECT_STRUCTURE.md)，只读本次任务涉及的部分。
- 构建环境及换行陷阱见 [开发环境](docs/DEVELOPMENT.md)；界面任务查 [UI 约定](docs/UI_STYLE.md)。
- 模块清单以 `settings.gradle.kts` 为准，依赖版本查 `gradle/libs.versions.toml`。架构边界由 `app/src/test/kotlin/io/shenread/architecture/ArchitectureTest.kt` 校验。
- `ARCHITECTURE.md` 概述当前架构；涉及具体功能时按需核对当前源码、相关文档和用户最新决定。
- 搜索优先限定模块，用 `rg -n`、`rg --files`；先看文件名和少量匹配，再读相关代码段，避免递归输出全仓库。
- 常规源码搜索跳过 `.git/`、`tmp/`、`build/`、`**/build/`、`.gradle/`、`.kotlin/`、`**/node_modules/`、`web/dist/`、`.corpus/`、`backup/` 和 `dictionaries/data/`；Git 内部数据通过 Git 命令查询。
- `third_party/`、历史文档及验收产物仅在相关任务中按需读取；词典任务先读 `dictionaries/README.md` 和 `dictionaries/FORMAT.md`。
- 大型词库、书源列表、日志及测试数据用本地脚本筛选、统计，只读取摘要和限量样例。

## Git 工作流程

Git 操作按 [贡献指南](CONTRIBUTING.md) 执行。

- 开始新改动前检查工作区，核对远端 `main`，从其最新提交建立 `<type>/<kebab-case>` 分支。继续已有任务时沿用该任务的分支并保留正在进行的改动。
- 提交前核对暂存区，只提交任务相关文件，并按改动范围运行下文的验证。提交标题和 PR 标题使用 Conventional Commits，例如 `fix(dictionary): 保留已安装词典`。
- 推送前运行 `python tools/check_git_conventions.py --base origin/main`。使用没有 `origin/main` 的隔离检出时，将 `--base` 指向已核实的目标 `main` 提交。创建或更新 PR 前，用 `--pr-title` 同时检查拟用标题。

## 开发约定

- 使用 Kotlin、Compose、Hilt、协程和 Flow；复用现有模块与约定插件，依赖统一在版本目录维护。
- `core` 不依赖 `feature` 或 `app`，feature 之间不直接依赖；导航由 app 编排。`core:model` 保持纯 Kotlin 叶子模块。
- UI 经 ViewModel / UseCase / Repository 访问数据，不直接调用 DAO；ViewModel 对外暴露只读状态，按生命周期收集 Flow。
- Readium、PDF、原生压缩库的实现类型分别留在 `core:epub`、`core:pdf`、`core:archive` 适配层内。
- 修改书源引擎时保持既有 JSON 规则与 Rhino JS 语义；使用固定兼容性夹具回归旧行为。
- UTF-8、LF、四空格，Kotlin 行长 120，细节以 `.editorconfig` 为准；Windows 脚本遵循 `.gitattributes`。
- 编辑前检查相关文件已有改动，保留用户工作；只格式化本次涉及的文件，避免全仓库重排。
- 不自动清理个人备份、词典主数据、签名文件或未跟踪源码；清理 `tmp/` 前先筛选仍有价值的脚本，需长期复用的迁入 `tools/`。
- 不读取或输出签名口令、密钥及本地凭据；环境配置参照 `local.properties.example`。

## 验证

在仓库根目录的 PowerShell 使用 `./gradlew.bat`，需要 JDK 25 和 Android SDK；网页命令在 `web/` 下执行。

按改动选择验证，先跑相关检查；出现失败或涉及跨模块影响时再扩大范围。

| 改动内容 | 优先验证 |
| --- | --- |
| Android 业务逻辑、数据与规则 | 相关模块单测；纯 JVM 模块使用 `test`，Android 模块使用 `testDebugUnitTest` |
| Kotlin 代码与界面实现 | 相关模块 `spotlessCheck`、`detekt`；交互变化补充对应设备测试或已有 Maestro 流程 |
| TXT 导入、书架打开、分页与续读 | 下方 Maestro 命令，包含当前 Debug APK 构建和真实界面验收 |
| 其他 Android 界面、手势或视觉效果 | 相关 `src/androidTest` 或专项设备验收；TXT Maestro 流程只覆盖其已声明的场景 |
| 网页代码与样式 | `corepack pnpm --filter shenread-web build`；进度逻辑加同包 `test:progress`，EPUB 加 `test:epub`；交互变化另做浏览器验收 |
| 模块依赖、分层或第三方引擎边界 | 架构测试及 `:app:assembleDebug` |
| 多端同步、局域网接口与设备恢复 | 相关单测及 `tools/testing/` 中对应专项脚本，按专题说明准备真实设备与服务 |
| 纯文档 | 链接、路径与 diff 检查 |

```powershell
# 当前 Windows 开发机：为本次终端会话指定 JDK，其他机器按实际安装路径调整
$env:JAVA_HOME = '<你的 JDK 25 安装路径>'
$env:PATH = "$env:JAVA_HOME/bin;$env:PATH"
# Android 模块示例：按改动替换模块路径与测试类
./gradlew.bat :feature:reader:testDebugUnitTest
./gradlew.bat :core:data:testDebugUnitTest --tests 'io.shenread.core.data.sync.ProgressSyncProtocolTest'
./gradlew.bat :feature:reader:spotlessCheck :feature:reader:detekt
# 分层或依赖调整
./gradlew.bat :app:testDebugUnitTest --tests 'io.shenread.architecture.*'
# 集成构建
./gradlew.bat :app:assembleDebug
```

- 纯 JVM 模块（如 `core:model`）使用 `:core:model:test`；设备测试放在 `src/androidTest`，需要设备或模拟器。
- 提交前全量门禁见 `docs/DEVELOPMENT.md` 和 `.github/workflows/ci.yml`，按改动范围执行适用检查并如实报告未运行项。
- 前端在根目录运行 `corepack pnpm install --frozen-lockfile`；网页命令使用 `corepack pnpm --filter shenread-web <脚本>`。
- TXT 真实界面验收：`./tools/testing/run-maestro-txt.ps1 -Device emulator-5554 -Build`。输出仅含通过数及失败摘要，详细产物按失败需要读取。
- 书源兼容性：运行固定夹具回归及适用的 Maestro 导入／搜索／发现／阅读流程。
- 纯文档修改检查链接、路径和 diff 即可。网页构建通过不代表真实手机接口或多端接续已验收。
- 重复验收优先复用脚本，默认汇报通过数与失败摘要；完整日志和截图保存本地，仅在定位失败或检查视觉效果时读取。未运行、跳过或环境阻塞的项目必须说明，不能计为通过。
- Android 验收遵循 [设备操作与截图](docs/DEVELOPMENT.md#设备操作与截图)：检查工具安装，按 CLI／桌面分工操作，必要截图先裁剪再读取。

## 维护本文件

只记录长期适用的开发约定和索引。新增模块或移动入口时同步项目结构；详细实现、验收日志和任务进度留在专题文档中。
