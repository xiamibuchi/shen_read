# 神羊阅读

神羊阅读是面向 Android 的阅读工具，支持书架管理、书源搜索、本地图书阅读、离线下载、书签标注、查词与听书，目前处于开发阶段。

中文名：**神羊阅读**。英文名：**ShenRead**。并列名称写作「神羊阅读」。

![神羊阅读图标](branding/app-icon-1024.png)

## 新机器上手

安装 JDK 25、Android SDK 37.2、Node.js 24 和 Corepack。将 `JAVA_HOME` 指向 JDK，把 `local.properties.example` 复制为 `local.properties` 后填入本机的 `sdk.dir`。接入设备测试时安装 Android SDK Platform-Tools，并设置 `ANDROID_HOME` 或把 `platform-tools` 加入 `PATH`。

在仓库根目录的 PowerShell 构建 Android Debug APK：

```powershell
./gradlew.bat :app:assembleDebug
```

只构建网页时：

```powershell
corepack pnpm install --frozen-lockfile
corepack pnpm --filter shenread-web build
```

签名文件、口令和 `local.properties` 留在本机。设备测试和工具配置见 [开发环境](docs/DEVELOPMENT.md)。

## 文档

- [开发导引](AGENTS.md)
- [贡献指南](CONTRIBUTING.md)
- [项目结构与定位入口](docs/PROJECT_STRUCTURE.md)
- [品牌名称与图标资源](branding/README.md)
- [开发环境](docs/DEVELOPMENT.md)
- [Android 手动发版](docs/ANDROID_RELEASE.md)
- [架构方案](ARCHITECTURE.md)
- [词库维护](dictionaries/README.md)

## 项目名称与兼容性

项目名为 `shen_view`，产品使用「神羊阅读」与羊角书页图标。项目所在文件夹名称可随本地环境而定。

应用标识为 `io.shenread.app`，项目源码使用 `io.shenread.*` 包名。书源格式和规则执行保持兼容；历史文档中的旧项目引用与验收记录保留原始名称。
