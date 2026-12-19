# 开发环境约定

## 一、换行符

源码和文档等文本文件使用 LF；`.bat`、`.cmd` 脚本在工作区使用 CRLF。二进制文件不进行换行转换。具体规则以 [`.gitattributes`](../.gitattributes) 和 [`.editorconfig`](../.editorconfig) 为准。

Git 的换行归一化可能让 `git status` 不显示工作区中的 CRLF，但 ktlint / Spotless 仍可能因此报错。`.gitattributes` 约束正常检出时的换行符，`.editorconfig` 为支持它的编辑器提供保存约定；它们不会自动修复已经存在或之后被改写的文件。

### 本地配置和自检

在仓库根目录的 PowerShell 中执行：

```powershell
git config --local core.autocrlf false
git config --local core.eol lf

# 列出属性要求 LF、但工作区为 CRLF 或混合换行的已跟踪文件
git ls-files --eol | Where-Object { $_ -match 'w/(crlf|mixed)\s+attr/.*eol=lf' }
```

空输出表示上述检查未发现异常；二进制文件、符合 CRLF 属性的脚本和未跟踪文件不在这条筛选结果中。也可用 `git ls-files --eol` 查看索引、工作区和 Git 属性的完整状态。

### 修复换行符

先确认异常文件属于本次工作范围并检查已有改动，再仅对需要修复的文件转换为 LF。避免直接批量重写整个工作区或运行全仓库 `spotlessApply`；格式化前先确认目标和影响范围。编辑器保存及脚本写文件时应保留 UTF-8、LF；Python 的 `write_text()` 可指定 `newline='\n'`。

## Git Bash 路径转换提示

Git Bash 可能把 adb 参数中的 `/sdcard/...` 转换成 Windows 路径，可仅对该命令设置：

```bash
MSYS_NO_PATHCONV=1 adb shell screencap -p /sdcard/a.png
```

本项目曾出现全局导出 `MSYS_NO_PATHCONV` 后 Gradle Wrapper 启动失败的情况。如果遇到 `Could not find or load main class org.gradle.wrapper.GradleWrapperMain`，可检查此变量并取消全局设置后重试。

## 二、构建环境

Android 整包需要 **JDK 25、Android SDK、Node.js 24 和 Corepack**（Gradle 9.9 与 AGP 9.5 均支持运行在 JDK 25 上，编译工具链与字节码目标同为 25）。即使不直接开发网页，Gradle 打包时也会生成内置前端资源。Windows 先在 PowerShell 设置本机 JDK 路径：

```powershell
$env:JAVA_HOME = '<你的 JDK 25 安装路径>'
$env:PATH = "$env:JAVA_HOME/bin;$env:PATH"
java -version
node --version
corepack --version
```

在仓库根目录按 [local.properties.example](../local.properties.example) 创建 `local.properties`，将 `sdk.dir` 指到本机 Android SDK。需要安装的编译 SDK 以 [BuildConfig.kt](../build-logic/convention/src/main/kotlin/BuildConfig.kt) 为准。使用仓库的 [Gradle Wrapper](../gradle/wrapper/gradle-wrapper.properties)，无需另装 Gradle。

从根目录运行 `./gradlew.bat :app:assembleDebug` 即可生成 Debug APK。首次构建会下载未缓存的 Gradle、Android 和前端依赖，Corepack 负责获取指定版本的 pnpm；不用提前逐包安装或手动复制网页产物。Android Studio 同样使用 JDK 25，并须让启动 Gradle 的环境能找到 Node.js 和 Corepack；Corepack 不在 `PATH` 时，可为该构建环境设置 `SHENREAD_COREPACK` 为实际的可执行文件路径。

## 三、常用检查

在仓库根目录的 PowerShell 执行，按改动范围选择检查；具体要求见 [开发约定](../AGENTS.md)，CI 检查见 [ci.yml](../.github/workflows/ci.yml)。

```powershell
# Android 模块单测与代码检查示例
./gradlew.bat :core:data:testDebugUnitTest
./gradlew.bat :feature:reader:spotlessCheck :feature:reader:detekt

# 指定测试类；纯 JVM 模块使用 test
./gradlew.bat :core:source-engine:testDebugUnitTest --tests '*InlineJsRuleTest*'
./gradlew.bat :core:model:test

# 模块依赖或分层变更
./gradlew.bat :app:testDebugUnitTest --tests 'io.shenread.architecture.*'
./gradlew.bat :app:assembleDebug

# TXT 导入、书架打开、分页和续读的设备验收
./tools/testing/run-maestro-txt.ps1 -Device emulator-5554 -Build
```

首次运行 Maestro 可执行 `./tools/testing/install-maestro.ps1`，或使用已安装的 Maestro。脚本接受 `-Maestro`，默认查找 `MAESTRO_HOME`、项目的工具目录和 `PATH`。ADB 查找顺序为 `-Adb`（脚本支持时）、`ADB`、Android SDK 的 `platform-tools` 和 `PATH`。带 `-Build` 的检查使用 JDK 25。

专项测试默认把产物写入 `build/acceptance/`，可用 `DEV_ARTIFACT_DIR` 和 `DEV_TMP_DIR` 指定本地目录。真机访问 WebDAV 测试服务时，用 `-Endpoint` 指定真机可访问的地址。默认的 `10.0.2.2` 用于 Android 模拟器。


其他界面和交互变更使用对应设备测试或专项验收；多端同步与局域网按专题文档运行专项脚本。设备验收需要准备对应模拟器或设备。常规 CI 包含 APK ABI 校验。GitHub 模拟器测试通过独立的手动工作流运行。

EPUB 连续阅读的常规回归由 `EpubFlowCompatibilityTest`、`ContinuousReadingWorkflowTest` 和 `ReaderPageTurnWorkflowTest` 等覆盖。需要在 GitHub 上验收时，进入 Actions → **Android emulator tests** → Run workflow，选择要验证的分支。该工作流在单台模拟器上顺序执行各模块设备测试，并上传测试结果和报告。

### 前端工作区

根目录的 [package.json](../package.json) 固定 pnpm 版本，[pnpm-workspace.yaml](../pnpm-workspace.yaml) 登记三个前端包；它们共用 [pnpm-lock.yaml](../pnpm-lock.yaml)。需要独立开发或测试前端时，从仓库根目录执行：

```powershell
corepack pnpm install --frozen-lockfile
corepack pnpm --filter shenread-web build
corepack pnpm --filter shenread-web test:progress
corepack pnpm --filter shenread-web test:epub
corepack pnpm --filter shenread-code-editor test
```

按改动选择测试；交互修改另做浏览器验收。更多网页测试入口见 [web/package.json](../web/package.json)。

| 前端包 | Android 打包任务 | APK 内资源目录 |
| --- | --- | --- |
| `shenread-web`（`web/`） | `:core:lan:buildWeb` | `assets/lan-web/` |
| `shenread-code-editor`（`core/editor/web/`） | `:core:editor:buildEditor` | `assets/code-editor/` |
| `shenread-web-console`（`core/data/web-console/`） | `:core:data:buildWebConsole` | `assets/web-console/` |

三个任务都依赖根任务 `:installFrontend`，同一次构建最多安装一次。再次执行时，输入和产物不变的任务会显示 `UP-TO-DATE`。修改资源构建逻辑后，连续运行两次同一条命令，确认第二次显示 `Reusing configuration cache`：

```powershell
./gradlew.bat --configuration-cache --configuration-cache-problems=fail `
    :core:data:buildWebConsole :core:editor:buildEditor :core:lan:buildWeb
```

整包仍用 `:app:assembleDebug` 验证。包含 KSP/Hilt 生成任务的构建保留已有保护，可能丢弃配置缓存；这不等于打包失败，也不影响未变化的资源任务保持 `UP-TO-DATE`。

### 更新依赖与锁文件

- **前端**：更改对应包的 `package.json` 后，在根目录运行 `corepack pnpm install --no-frozen-lockfile` 更新统一锁文件。一起提交变更的清单和 `pnpm-lock.yaml`，再用 `--frozen-lockfile` 重装验证。没有计划更新依赖时，遇到锁不匹配先检查清单和锁文件是否来自同一版本，不要直接重写锁。
- **Android/JVM**：所需版本在 [gradle/libs.versions.toml](../gradle/libs.versions.toml) 或模块依赖声明中管理；模块的 `gradle.lockfile` 固定编译和运行时类路径的解析结果，包括传递依赖。修改声明后，在根目录运行 `./gradlew.bat resolveLockedDependencies --write-locks --no-configuration-cache`，审查锁文件差异并与声明一起提交，再用不带 `--write-locks` 的正常构建验证。不要手改锁，也不要在日常构建或 CI 中重写锁。

### 质量检查

| 工具 | 管什么 |
|---|---|
| ktlint（经 Spotless） | 格式：缩进、换行、import 顺序、行长 |
| detekt | 静态分析：复杂度、未使用参数等 |
| Konsist | 架构约束：分层依赖、命名、包位置 |

`legacy:*` 模块的质量门禁在根项目单独配置，detekt 用 `config/detekt/legacy-baseline.xml` 冻结存量违规。普通模块的 detekt baseline 按模块隔离，放在各自目录的 `detekt-baseline.xml`：`./gradlew detektBaseline` 只写有违规的模块，多模块之间不会互相覆盖；新增违规会直接让构建失败，确认是存量问题才重新生成对应模块的 baseline。旧书源参考实现已迁移为固定兼容性夹具并删除，测试正常纳入 ktlint/detekt。

---

## 四、签名

本地签名见 [Release 签名](SIGNING.md)。GitHub Secrets、版本和 APK 发布见 [Android 手动发版](ANDROID_RELEASE.md)。

## 五、包含书源的安装包

普通构建不预置书源。需要把本地书源 JSON 数组内置到特定安装包时，将以下示例路径替换为实际文件路径，在根目录执行：

```powershell
./gradlew.bat :app:assembleRelease '-PbundledSourcesFile=path/to/book-sources.json'
```

Debug 可改用 `:app:assembleDebug`。构建从指定文件生成 `sources/bundled-sources.json` 资产，个人备份不复制进源码。
主进程首次启动时只添加本机缺少的书源，保留已有规则、分组与启停；成功后记为已处理，后续启动不会恢复用户删除的书源。
失败会回滚整批导入，并在下次启动重试。未传该参数的后续构建不会残留旧的内置书源。

## 六、Compose 界面实时调试

调整 Android Compose 样式时，在 Android Studio 打开本项目，进入 **Settings → Editor → Live Edit**，选择
**Live Edit → Push Edits Automatically**。选中目标模拟器和 `app` 运行配置，从 Studio 运行一次 Debug 应用；
保持 Studio 与该运行会话开启。本机测试模拟器可用 `emulator -list-avds` 查看。
新会话仍需从 Studio 运行应用，直接安装 APK 不会建立 Live Edit 会话。

Live Edit 适用于运行中 Composable 函数内的受支持代码改动。资源、依赖、函数签名等改动仍可能需要重新构建。
Agent 从 Studio 外修改文件后，须确认 Studio 识别了改动，并以模拟器上的实际效果验证推送；仅保存文件不算热更新成功。
若同步报找不到 JDK 25，可在本机用户级 `~/.gradle/gradle.properties` 中保留原有内容并添加
`org.gradle.java.installations.paths=<你的 JDK 25 安装路径>`（路径按实际安装位置调整）。

### 设备操作与截图

- **新机器**：先运行 `android --version`；缺失时按 `android-cli` Skill 安装，Windows 也可下载并执行 [Google 官方安装脚本](https://dl.google.com/android/cli/latest/windows_x86_64/install.cmd)。SDK 路径按本机配置，不照搬其他机器。
- **CLI**：启动 Studio 进程；用 `android studio check` 查连接、`android studio open-file` 打开文件；构建用 Gradle，设备／安装／启动／日志／界面树用 Android CLI 或 SDK 工具（adb、emulator）。参数查 `--help`，显式指定目标设备。
- **桌面**：选择 Studio 运行配置／设备、触发 Run／Debug、配置 Live Edit 或手动推送；当前 CLI／MCP 无对应接口时必须用桌面工具。优先窗口与无障碍树、IDE 动作或快捷键，不逐步截图。安装 APK 不替代 Studio 建立 Live Edit 会话。
- **截图**：仅用于视觉验收、定位信息不足或异常排查；先本地裁剪到目标区域（保留必要上下文），按需缩小并保证文字清晰，再交给模型。原图留本地，不重复传原图与裁剪图；整页布局问题可查看完整应用画面。
- **格式**：CLI／adb 截图通常为 PNG；接收端支持时可转 WebP，文字细节优先无损。减小文件体积不等于减少视觉 token，优先少图、裁剪；不假定宿主自动处理。
- **验收**：视觉改动仍须查看目标设备实际效果；界面树、构建或推送日志不能替代。效果明确后不重复截图，简报通过／失败／未运行项。
