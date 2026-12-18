# 五仓库书源在线回归（2026-11-20）

本次核查各仓库实际随附的 **Legado JSON 书源**，原样导入神羊阅读解析器并执行真实联网探针。没有把其它格式的图源插件、本地文件阅读、WebDAV 或应用下载地址当作 Legado 书源。

## 严格 TLS 探针的历史结果

| 仓库 | 随附的 Legado 书源 | 在线结果 |
| --- | --- | --- |
| [legado-E](https://github.com/Luoyacheng/legado-E) | 1 条：消消乐听书 | 搜索阶段被 TLS 域名校验阻断；详情、目录、正文未执行 |
| [legado-with-MD3](https://github.com/HapeLee/legado-with-MD3) | 1 条：消消乐听书 | 独立执行得到相同 TLS 阻断；与上行是同一个源 |
| [OmiComic](https://github.com/lorcinv/OmiComic) | 0 条 | 不适用：本地漫画／文件阅读器，未提供该规则格式的在线源 |
| [HomuraReader](https://github.com/Leon-Ning-san/HomuraReader) | 0 条 | 不适用：本地及 WebDAV 文件引用；不属于 Legado 规则源，也没有用户提供的 WebDAV 账户用于此项测试 |
| [Fushi](https://github.com/hajisensai/fushi) | 0 条 | 不适用：其在线内容／Mihon、Aniyomi 扩展使用不同协议，不计入 Legado 解析器通过数 |

合计 **2 条仓库记录、1 个独立书源；0 条完成在线全链路，2 条记录被传输层阻断，3 个仓库不适用**。探针 Gradle 任务成功只表示执行完毕，不表示书源通过。不适用项目也不计为通过。

## 阻断详情

- 两仓库源文件均为 `app/src/main/assets/defaultData/bookSources.json`，Git blob 为 `386a1e8bee1bdff61c4362db6996add7ec6b29a1`，内容相同。
- 搜索地址：`https://www.kaixin7days.com/book-service/bookMgt/findBookName`，源声明 POST。
- 对端证书的 subjectAltNames 为 `27.124.42.205`、`27.124.42.215`、`27.124.42.225`，不覆盖 `www.kaixin7days.com`，因此主机名校验失败。
- 这不是一次规则解析成功或失败的证明，也不足以判断是站点迁移、域名现状还是网络解析环境问题。这次记录来自修改前的严格 TLS 探针；后续源码核查确认 legado-E／MD3 的默认 OkHttp 均跳过证书链和主机名校验，Cronet 失败会回退 OkHttp，因此此阻断不能视为分支等价兼容性失败。当前已按用户要求统一为宽松 TLS，以下历史结果不代表修改后结果。
- 原规则还带有旧占位符 `searchKey`／`searchPage` 和 `JSON.parsesource.getLoginHeader()` 等脚本内容；由于 TLS 阻断，本轮不能确认其后续登录、搜索、目录与音频资源链路可用。

## 统一宽松 TLS 后复测（2026-11-20）

- 用户要求与 legado-E／MD3 保持一致，书源 HTTP、网页 SSL 回调及音视频播放／下载统一放宽证书验证，移除域名白名单和逐站确认弹窗。
- 两仓库随附源的 blob 相同，本次对其中一份原始 JSON 执行全阶段探针，未修改源规则。关键词为“斗破苍穹”“剑来”，请求超时 12 秒。
- 本次未再出现证书异常，探针最终报告 `SEARCH: 关键词 剑来 无结果`。详情、目录与音频仍未进入；这不是完整可用的证明，也不能仅凭无结果判定是源脚本还是站点业务问题。
- 传输回归 6 项、直接文件下载回归 7 项、架构检查 21 项通过，Debug APK 构建通过；未在设备上验收播放或 WebView 证书回调。
- 四个涉及模块的 Spotless 检查通过；app／书源模块 detekt 通过。data／阅读模块 detekt 分别有 40／29 项现有问题，位于未修改的 DNS 解析、导入探针、本地文件仓库、正文阅读与弹幕文件，未计为通过。
- 在线探针原始结果保留在任务产物 `source-global-tls/20261120T012001-018dc48e/results-full.jsonl`，与旧严格 TLS 结果分开保留。

## 搜索与播放链路深入诊断（2026-11-20）

结论：当前这条源无法走通在线听书链路，既有上游接口异常，也有本地兼容缺口。不能把前次“搜索无结果”理解为正确的 POST 已取得空书单。

### 应用引擎实测

新增手动启用的 `LiveAudioSourceDiagnosticTest`，使用同一份原始规则，以“三国演义”为关键词，经真实 `OkHttpHostServices` 记录请求；不修改生产书源，也不持久化登录凭据。

| 诊断方式 | 实际请求与结果 |
| --- | --- |
| 原始规则、普通 JS 模式 | 搜索实际成为 GET；跟随跳转后为 HTTP 200、`text/html`，解析得到 0 条 |
| 原始规则、严格 JS 模式 | 在发请求前暴露 `ReferenceError: searchPage is not defined` |
| 仅在内存中纠正 `searchKey`／`{{searchPage}}`，严格 JS 模式 | 发出正确 POST，body 为 `{"title":"三国演义","pageNum":1,"pageSize":100}`；响应仍为跳转后的 HTML；随后报 `TypeError: body is not a function` |
| 不跟随跳转访问访客登录 | HTTP 302，Location 指向其它域名，不是登录 JSON |

应用本轮实际最终地址位于 `df19.hbjffjj.cn`。独立 HTTP 探针也观察到搜索／分类／访客登录跳往其它域名，跟随后的某轮最终页面位于 `www.fdgnzhdr.cc`，为含下载页面脚本的 HTML。没有执行这些页面脚本或下载页面中的应用。域名响应现状可以确认，无法据此断言是域名过期、用途改变还是当前网络环境导致。

### 本地可定位的缺口

1. 原源的旧占位符没有得到兼容：`searchKey` 仍是字面量，`{{searchPage}}` 在当前 JS 上下文未定义。普通模式吞掉错误后产生无效 JSON 选项，`UrlRuleParser.parseOptions` 回退默认参数，把原本的 POST 改成了 GET。
2. 原源登录检测使用 `JSON.parse(result.body())`；当前 `JsResponse` 只有 `body` 属性，缺少该调用方法。上游即使恢复，这条登录检测也会失败。严格模式本次已实际复现。
3. 原源 `ruleContent.content` 为空；当前 `effectiveContentRule` 不接受空规则，音频内容解析会直接返回空。这是源码确认的后续阻断，本轮未将其记为已在线执行的阶段。
4. 发现脚本还含 `JSON.parsesource.getLoginHeader()` 原文错误；需要与前三项分别处理，不能靠放宽 TLS 修复。

本轮仅新增诊断工具和报告，未修改生产引擎行为，也未把临时纠正占位符的副本写回书源。

### 播放验证边界

- 搜索、访客登录和分类均未取得有效业务数据，因此没有真实书籍 ID、章节 ID、授权信息或音频 URL，目录→音频→Media3 解码播放无法继续，**未验收通过**。
- 对原音频路由 `https://www.shuidi.online/fileMgt/getAudioByChapterId` 的无章节参数存活探测返回 404；HTTP 版本返回 403。由于没有有效章节参数，这只能证明本次路由探测失败，不能当成有效章节播放请求的结果。目录路由的独立无书籍参数探测发生连接重置。
- 未用其它站点音频或虚构章节代替此源，也未启动设备播放一个无效地址；无法以本轮结果判断播放器解码能力是否正常。
- 后续要验收真实播放，需要先修复上述兼容缺口，并获得能返回书籍／目录数据的有效服务地址或有效章节样例。仅修改关键词或放宽证书无法让当前上游返回音频。

手动复测：`AUDIO_SOURCE_INPUT` 指向单条原始书源 JSON 对象，`AUDIO_SOURCE_OUTPUT` 指向任务产物目录，运行 `:core:data:testDebugUnitTest --tests '*LiveAudioSourceDiagnosticTest'`。JUnit 执行成功只代表诊断完成，不能计作书源通过。原始规则副本、引擎请求摘要与日志保留于任务产物 `audio-source-investigate/20261120T015643-388d4cfd/`；两轮独立 HTTP 探针摘要分别保留于 `20261120T015431-df192767`、`20261120T015500-6b24acb7`。

## 来源快照与方法

| 仓库 | 本轮树快照 |
| --- | --- |
| legado-E | `8b87c5aba4df91c39a3a0939a68a1180b9f2ee1c` |
| legado-with-MD3 | `db3d401d96709affde39e2fa271d38650ff0f568` |
| OmiComic | `9ec3219a394e2e0f6012e5738e6a048b19ef346e` |
| HomuraReader | `6a5553a3955ea53c11da5a1f3091e3142142728a` |
| Fushi | `31324110b598c6fe5fa4d9b6eb897dfb9e08f5bc` |

核对了完整、未截断的仓库文件树；三个非 Legado 仓库的 `bookSourceUrl` 代码搜索均无命中。结合 OmiComic README、HomuraReader 的 `src/services/remoteBookSource.ts`、Fushi README 的内容集成说明判断适用范围；不能把一次代码搜索单独当作完整兼容证明。

两个源分别使用 `SourceImportValidationRunTest`、`SOURCE_CHECK_STAGES=full`、单并发、10 秒网络超时，关键词“三国演义／西游记”。两个 JSON 文件和逐源 JSONL 结果独立保存；输入没有替换为第三方社区源，也没有修改原规则以绕开失败。

原始 GitHub 回执、输入、联网结果和命令日志保存于本次任务产物目录 `artifacts/open-source-reader-comparison/2026-11-20/`。此路径是本机验收产物，不是跨机器运行依赖。固定夹具和设备回归验证实现能力，不能替代这里的在线结果。

## 扩展合集回归

源仓库 1340 合集的 601 条搜索／发现与 26 条音频源回归见 [1340 合集基线](AUDIO_SOURCE_REPAIR.md#1340-合集基线)，含荔枝 FM 的设备解码播放回执。
