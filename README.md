<p align="center">
  <img src="branding/app-icon-1024.png" alt="神羊阅读图标" width="112">
</p>

<h1 align="center">神羊阅读 · ShenRead</h1>

<p align="center">支持本地图书、在线书源、离线查词和局域网阅读的 Android 阅读器。</p>

<p align="center">
  <a href="https://github.com/xiamibuchi/shen_read/releases">版本下载</a>
  ·
  <a href="https://github.com/xiamibuchi/shen_read/issues">问题反馈</a>
</p>

## 主要功能

- **多格式阅读** — TXT、EPUB、PDF、MOBI 及漫画压缩包，支持本地导入、书架分组与阅读进度记录。
- **在线书源** — 搜索、发现、书源编辑与规则调试，兼容既有书源格式。
- **阅读体验** — 字体、主题、排版和翻页设置，支持书签、标注、正文搜索、听书与在线翻译。
- **离线词典** — 汉汉、汉英、英汉词典可分别下载，也支持本地 MDict（MDX）导入。
- **局域网阅读** — 在电脑浏览器中管理书架、传输图书、阅读并接续手机上的阅读位置。

## 安装

项目目前处于开发阶段，支持 Android 12 及以上版本。安装包在 [GitHub Releases](https://github.com/xiamibuchi/shen_read/releases) 发布，按设备架构选择 APK。

| 安装包 | 适用设备 |
| --- | --- |
| ARM64（`arm64-v8a`） | 大多数 Android 手机和平板 |
| x64（`x86_64`） | x86_64 模拟器及对应架构设备 |
| 通用版（`universal`） | 同时支持以上两种架构 |

词典可在应用的「设置 → 离线词典」中按需下载。

## 本地开发

项目使用 Kotlin、Jetpack Compose、Hilt，以及 React 和 TypeScript。

安装 JDK 25、Android SDK 37.2、Node.js 24 和 Corepack，设置 `JAVA_HOME`，将 `local.properties.example` 复制为 `local.properties` 并配置 `sdk.dir`。

在仓库根目录执行以下命令构建 Android Debug APK。

```powershell
./gradlew.bat :app:assembleDebug
```

网页开发与构建参见 [网页客户端](web/README.md)。签名文件、口令及本地配置留在开发机器。详细环境配置见 [开发环境](docs/DEVELOPMENT.md)。

## 开发文档

- [贡献指南](CONTRIBUTING.md) · [开发导引](AGENTS.md)
- [项目结构](docs/PROJECT_STRUCTURE.md) · [架构设计](ARCHITECTURE.md)
- [Android 发布](docs/ANDROID_RELEASE.md) · [词典维护](dictionaries/README.md)
- [品牌与图标](branding/README.md)
