# Android 共享代码编辑器

Android 代码与规则字段统一使用 `core:editor` 的 `CodeEditorField`。CodeMirror 6 及语言依赖通过
仓库根目录的 `pnpm-lock.yaml` 固定版本，Gradle 构建生成 APK assets，不需要在运行时联网下载编辑器或启动局域网服务。

## 业务接入

```kotlin
CodeEditorField(
    value = draft,
    onValueChange = { draft = it },
    label = "规则 JSON",
    language = EditorLanguage.JSON,
)
```

字段显示有长度限制的预览，点击“编辑”进入全屏；只有“保存修改”才把文档交回业务表单。业务表单自身的保存、导入、
试跑仍沿用原流程。取消时提示放弃未应用的修改。普通名称、地址、密码、分组与数值继续使用原生表单。
只读调试结果使用 `readOnly = true`，提供语言切换、搜索与复制。

首批入口：书源 JSON／脚本／规则字段、书源草稿和独立调试的输入及输出、源变量／Cookie 编辑、
订阅源 JSON／脚本／HTML／CSS／规则字段及导入和调试结果、替换规则 JSON／匹配／替换／预览样例。

支持 JSON、JavaScript、HTML、CSS、XML、阅读规则、正则和纯文本；自动识别后也可以手动切换。
HTML 使用其语言包的嵌套 JS／CSS 支持；JSON 字符串里的脚本保持 JSON 字符串语义，通过字段表单解码后展开编辑。
阅读规则和正则当前提供轻量词法高亮。源字段与 Rhino／网页脚本使用不同补全数据，点击“补全”显式触发，
避免输入法选词时弹出代码建议。语义执行继续由现有 Rhino／规则引擎或 Kotlin 正则处理，编辑器不执行输入的脚本。

## 文档、通信与性能

一个编辑会话由一个 WebView 持有文档、撤销栈和选区；表单列表不为每个字段常驻 WebView。
初始载入和保存使用 32768 UTF-16 代码单元的分块协议，检查序号、文档版本及总长度，跨块 emoji 保持原样。
当前最大文档长度是 16 Mi UTF-16 代码单元；字段预览最多取 360 个代码单元、四行。

输入时仅回传修改标志和文档长度；不逐键整篇回写、不逐键重新创建编辑器。
JSON 检查在输入空闲 1200 ms 且无组合输入时发送给 Web Worker；格式化也在 Worker 执行。
返回结果必须匹配文档版本。拼音组合期间不应用诊断或格式化，不接管代码补全；保存等待组合完成，
仍有未确认候选词时提示先完成输入。颜色取自当前 Material 主题，文字缩放跟随系统。

编辑器加载固定的 `https://appassets.androidplatform.net/assets/code-editor/` 本地资源，
消息仅接受可信主框架。拒绝外部导航、网络资源、file/content 访问，用户文本通过数据协议传入。
第三方许可证一并生成到 assets 的 `LICENSES.txt`。

当前未保存编辑只在活动会话内；没有跨进程崩溃恢复草稿。JSON 有后台语法诊断和错误跳转；
其他语言的完整语义诊断、语言服务器、断点与逐规则追踪不属于 CodeMirror 组件本身。

## 构建与验证

需要现有 JDK 21、Android SDK 和 Node/npm。构建资产独立于 `web/` 的局域网页面，资源路径也独立。

```powershell
pwsh -NoProfile -File ~/.config/dev-storage/run.ps1 shared-editor pwsh -NoProfile -File tools/testing/run-editor-checks.ps1 Unit
pwsh -NoProfile -File ~/.config/dev-storage/run.ps1 shared-editor pwsh -NoProfile -File tools/testing/run-editor-checks.ps1 Build
pwsh -NoProfile -File ~/.config/dev-storage/run.ps1 shared-editor pwsh -NoProfile -File tools/testing/run-editor-checks.ps1 Quality
pwsh -NoProfile -File ~/.config/dev-storage/run.ps1 shared-editor pwsh -NoProfile -File tools/testing/run-editor-checks.ps1 Device
```

`Format` 只格式化本次改动涉及的 Kotlin 文件；`Symbols` 用于已有 KSP 生成结果缺失时定向重新生成 data/lan 符号。
脚本将命令、退出状态及日志写入任务 artifacts；CI 另有编辑器网页测试和资源构建任务。

设备测试检查离线页面、5 MiB 单行与跨块 emoji 保存、撤销、JSON 格式化及取消对表单的隔离，
并通过 Fcitx5 的真实键盘点击检查行内拼音组合和中文候选提交。此专项需要已安装 Fcitx5，并在
Pinyin → Preedit Mode 选择 Composing pinyin；没有该输入法的 CI 会跳过标记为 `SpecialDeviceTest` 的专项。
测试结束恢复之前的默认输入法与启用状态。
真实输入法、实际输入到显示的延迟和长文本滚动仍需按测试结果分别记录，不能用构建或程序化插入代替。

2026-11-21 本机：11 项编辑器网页测试、22 项架构测试和 Debug 构建通过。
手机设备流程已覆盖 5 MiB 单行、跨块 emoji、撤销、后台 JSON 格式化、取消编辑与真实拼音行内预编辑和候选提交。
实际截图额外检查编辑器文字有绘制，避免仅有 DOM 节点而容器高度为零。尚未覆盖其他输入法、真实手机和端到端延迟。
