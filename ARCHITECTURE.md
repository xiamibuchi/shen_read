# 神羊阅读 · ShenRead 架构说明

项目名为 `shen_view`，产品名为「神羊阅读 · ShenRead」，项目源码使用 `io.shenread.*` 包名。品牌约定见 [品牌说明](branding/README.md)。

本文概述当前架构边界和主要数据流；模块清单、依赖版本和具体行为分别以 [settings.gradle.kts](settings.gradle.kts)、[版本目录](gradle/libs.versions.toml)及源码为准。功能入口和专题文档索引见 [项目结构](docs/PROJECT_STRUCTURE.md)。

## 模块与依赖

- `app` 负责应用入口、导航及依赖装配；`feature:*` 负责功能界面与 ViewModel，功能之间通过 app 导航和共享层协作。
- `core:model` 是纯 Kotlin 叶子模块；`core:contracts` 定义跨模块契约，`core:domain` 使用契约和共享模型组织业务，`core:data` 实现 Repository 并编排数据源。
- `core:database` 和 `core:datastore` 提供持久化，`core:lan` 提供局域网能力；`core:designsystem` 和 `core:ui` 提供共享界面能力。
- `core:source-engine` 负责书源规则执行，`legacy:rhino` 保留脚本运行时兼容能力。`core:epub`、`core:pdf`、`core:mobi` 和 `core:archive` 提供格式适配。
- `sync:work` 承担后台任务；`web` 是局域网管理和阅读网页，其资源由 `core:lan` 集成。

依赖方向和实现类型边界由 [架构测试](app/src/test/kotlin/io/shenread/architecture/ArchitectureTest.kt)校验。主要约束包括：`core` 不依赖 `feature` 或 `app`；feature 之间不直接依赖；其他模块不依赖 `app`；`core:model` 保持叶子模块；`core:domain` 不依赖 `core:data`。Readium、PDF 引擎和原生压缩库的实现类型分别留在对应适配层。具体检查范围以测试代码为准。

## 状态与数据流

界面通过 ViewModel、UseCase 或 Repository 访问数据，不直接调用 DAO；ViewModel 对外暴露只读状态，界面按生命周期收集 Flow。互斥状态可用密封类型表达，独立状态可组合为数据类，避免产生无意义的状态组合。

Repository 负责协调本地持久化、网络及格式适配。Room 管理数据库结构，DataStore 保存偏好设置；跨设备和网页相关行为由数据层、局域网模块及后台任务协同处理。数据模型和同步边界按具体功能查阅专题文档，不假设所有数据都经过同一条路径。

## 阅读与格式边界

阅读界面及交互位于 `feature:reader`；本地图书管理和导入位于数据层。TXT 使用托管资产、流式索引和阅读锚点，设计与验证边界见 [TXT 实现与设计](docs/TXT_IMPORT_DESIGN.md)。EPUB、PDF、MOBI 和压缩包由各自适配模块处理，阅读能力和限制见 [阅读指南](docs/READING_GUIDE.md)及相关专题文档。

## 书源兼容性

书源 JSON 格式和 Rhino JS 规则语义是兼容性约束。修改规则引擎时，应保留既有行为，并运行固定兼容性夹具回归。

## 数据库与构建

Room schema 与迁移代码位于 `core:database`。数据库版本、迁移链和迁移测试以该模块源码为准；结构变更应保留已有用户数据，并补充适用的迁移验证。依赖和工具版本由 [版本目录](gradle/libs.versions.toml)、[Gradle Wrapper](gradle/wrapper/gradle-wrapper.properties)以及 `build-logic` 维护。当前构建仍配置 core library desugaring，是否需要调整应结合依赖和构建结果验证。

## 验证与文档入口

分层或模块依赖变化运行架构测试及应用集成构建；其他修改按涉及模块运行对应测试和检查。命令、环境及设备验收要求见 [开发环境](docs/DEVELOPMENT.md)和 [开发约定](AGENTS.md)。书源、阅读、同步和局域网等专题的入口见 [项目结构](docs/PROJECT_STRUCTURE.md)。
