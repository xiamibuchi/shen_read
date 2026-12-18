# 分支书源兼容清单

本清单记录神羊阅读对阅读生态字段的实际执行情况。核查对象包括 [legado-E](https://github.com/Luoyacheng/legado-E)、[OmiComic](https://github.com/lorcinv/OmiComic)、[HomuraReader](https://github.com/Leon-Ning-san/HomuraReader)、[fushi](https://github.com/hajisensai/fushi)、[legado-with-MD3](https://github.com/HapeLee/legado-with-MD3)。兼容共享规则格式，不表示复制了这些应用的全部页面、播放器或平台功能，也不表示每个分支都定义了表内全部字段。

最新音频引擎缺口、站点对照与设备播放结果见[音频源修复记录](AUDIO_SOURCE_REPAIR.md)，涵盖列表流水线、书籍变量、二进制响应、异步 WebView 与广播 TS 播放。

## 当前完整性结论（2026-11-20）

已补齐上一轮逐方法核查确认的 source 门面、共享缓存、响应快照和章节购买执行缺口。固定夹具及设备回归只代表列出的样例，不等同于所有站点或未来分支百分之百兼容。

Sigma 即本次对照的 Luoyacheng/legado-E，README 标为“阅读Sigma”。固定版本为 Sigma 8b87c5aba4df91c39a3a0939a68a1180b9f2ee1c、MD3 db3d401d96709affde39e2fa271d38650ff0f568。

| 本轮补齐 | 实际行为 |
| --- | --- |
| source 方法 | getSource/getKey/getTag/getLoginJs/login、三种 Header/Info Map（含 MD3 指定 userAgent 的 getHeaderMap 重载）、临时变量、evalJS 的映射及函数绑定；继承工具方法委派至本次 java 上下文 |
| 刷新和限速 | source.refreshExplore 更新真实发现版本，refreshJSLib 清除实际库缓存；putConcurrent 修改进程内有效限速，不覆盖导入字段 |
| 嵌套脚本 | 内层成功或抛错后恢复外层 source/java/result/src/book/chapter 及临时注入名称；首次创建 Rhino Context 前先初始化引擎 |
| 共享缓存 | 与分支一致跨源共享 cache；支持 ByteArray、数值、文件互读、过期和磁盘持久化；登录与源变量仍分源保存 |
| 响应快照 | raw() 保留真实二进制响应、最终请求方法、头与正文；每次读取独立，不持有原网络连接 |
| 网页门面 | typed cache、source 方法、结构化规则与分支元数据；参数与结果保持值传递，不暴露原生反射对象；页面缓存接入真实磁盘 |
| 章节购买 | 图书详情菜单“章节购买”先弹原生确认；仅匹配当前已读章节，重名或未知章节报错；注入 book/chapter/title/baseUrl；URL 返回打开浏览器，true 返回清除当前章缓存并刷新目录；重复提交去重，换源后不清新源缓存 |
| 规则升级 | 增加 ruleReview 结构并保留原始 JSON；书籍变量改用稳定执行规则指纹并迁移旧哈希键，排序与权重变动不丢变量 |

需纠正上一轮缺口表：本次固定的 Sigma 版本未检出 mainJs。评论扩展实际名为 ruleReview，上游存在模型／编辑字段，部分操作注明未来实现，但未找到可对齐的评论执行流程；本地保留并暴露其结构，不虚构运行约定。网页隔离、浏览器平台约束及 raw 快照的边界仍见下文。

## 净化规则

| 能力 | 当前行为 |
| --- | --- |
| 匹配与替换 | 正则捕获组、字面替换、按顺序应用；单条无效规则不清空正文 |
| `scope` | 按书名或书源 URL 判断适用范围；空范围全局适用 |
| `excludeScope` | 排除优先于包含范围；空书名／空 URL 不参与匹配 |
| `scopeSourceUrl` | 保留神羊阅读原有精确书源范围限制，与上述范围共同生效 |
| `timeoutMillisecond` | 限制正则运行；超时保留这条规则执行前的文本与位置映射，不提交半截结果 |
| 标题、正文、书源信息 | 各自的作用开关继续有效；搜索与正文处理传入书名 |
| 顺序字段细节 | 导入优先 `order`，缺少时读取 `sortOrder`；导出同时带两者 |
| 缺省正则细节 | 外部 JSON 未声明 `isRegex` 时按正则处理；在应用内新建时仍可选择字面匹配 |

数据库 18→19 为旧规则补齐范围、排除和超时列，旧规则默认仍适用于原有范围。

## 书源 JS、登录与图片

| 能力 | 当前行为 |
| --- | --- |
| `jsLib` | 支持内联、`@js:`、`<js>` 以及“名称→HTTP(S)库地址”JSON；远程库按声明顺序执行，分源缓存一小时 |
| 共用库执行入口 | 搜索／详情／目录／正文、发现、图片解密、事件、内容订阅均加载库 |
| 动态 `header` | 支持 JS 返回对象或 JSON 字符串；图片、订阅文章资源也应用 |
| `loginCheckJs` | 接收真实响应；返回字符串替换正文，返回 `JsResponse` 则采用新响应的正文、状态码、最终 URL 和响应头 |
| source 变量 | `getVariable/setVariable/putVariable`、`get/put` 持久化，运行期间读取最新值 |
| 登录数据 | `getLoginHeader/putLoginHeader/removeLoginHeader` 与 `getLoginInfo/putLoginInfo/removeLoginInfo` 接口；同时提供分支 Map 门面与显式 login 调用 |
| 图片解密 | 封面解码与漫画字节解码保留各自返回约定，注入书源、库、动态请求头和持久变量；解密失败按错误处理 |

普通解析保留原有宽松内联库行为；图片、事件和诊断路径报告库执行错误。网页通过明确的 JavaScript 门面调用原生能力，不直接取得 Java 对象。

## JS 引擎分支对照修复（2026-11-20）

对照 legado-E 固定版本 `8b87c5aba4df91c39a3a0939a68a1180b9f2ee1c` 与 MD3 `db3d401d96709affde39e2fa271d38650ff0f568` 的 `AnalyzeUrl.evalJS`、`StrResponse`，并核对 E 的 `CacheManager`／`WebBook` 登录检测调用链。本轮不是两个分支全部 API 的完全复刻。

| 修复点 | 当前行为 |
| --- | --- |
| 搜索绑定 | 在 JS 库执行前绑定 `key/page`；URL JS、列表项和嵌套请求共享本次操作的上下文，独立操作不串关键词 |
| 旧搜索写法 | `searchKey` 的 JSON 字符串占位、`searchPage`／`searchKey` JS 别名；JSON 字符串关键词使用 JSON 转义 |
| 变量存取 | `java.put(key,value)` 按 JS 字符串语义保存；已存储变量的单参 `java.get(key)` 读取变量，未命中保留原网络请求兼容；未知变量明确使用 `java.getVariable(key)` |
| 响应方法 | `body()`、`url()`、`code()`、`headers()`；`raw()` 为独立 OkHttp 响应快照，支持头、最终请求方法／正文及二进制响应读取，不持有原连接 |
| 原属性读取 | `body/url` 使用可调用值适配；支持直接规则求值、字符串转换、正文 length／substring 等操作；严格字符串类型比较宜使用 `body()` 的返回值 |
| 网络桥 | `java.connect/ajax/ajaxAll` 解析 URL 后的 method／body／headers／超时等选项；嵌套请求保留搜索变量及 Cookie 所属源 |
| 登录重试 | 注入可重放的请求 `url`，保留 POST／body；检测脚本返回新响应时真正采用，字符串返回行为保留 |
| 本地响应 | `data:` 文本／Base64 地址由本地解码，不发送到 HTTP 客户端；宿主读取上限仍按解码后字节数计算 |
| 缓存 | 绑定 `cache`，支持字符串、数值、ByteArray、putFile／getFile、内存接口和秒级过期；运行时使用共享脚本缓存目录持久化，纯 JVM 无目录时使用有界内存缓存 |
| 错误参数 | 显式请求选项不是有效 JSON 时报告解析错误，禁止静默回退成 GET |
| 发布保护 | 新 JS 门面、缓存记录及 raw 响应公开接口补充 R8 保留规则；提供独立包名的 Release R8 验证构建，执行结果见本页末尾 |

脚本缓存跨源共享，与分支 CacheManager 语义对齐；登录与变量仍分源保存。raw 为脱离连接的快照，不提供完整 OkHttp 活连接所有权；本轮不涉及各分支 TTS 专属绑定。后续音频修复已补齐空音频正文规则沿用章节地址、跨操作书籍变量等缺口，详见[音频源修复记录](AUDIO_SOURCE_REPAIR.md)；它们不再属于待补项。

固定覆盖：`JsResponseCompatibilityTest`、`JsSourceCacheTest`、`JsSearchCompatibilityTest`、`UrlRuleTest`、`SourceDownloadLimitTest`，并执行全部引擎单测。真实 601 条语料及设备播放的修复后记录见 [1340 合集基线](AUDIO_SOURCE_REPAIR.md#1340-合集基线)。

## 事件、自定义按钮与发现筛选

启用 `eventListener` 且存在 `ruleContent.callBackJs` 时执行回调，注入 `event`、`result`、`source`、`book`、`chapter`。同一本书的后台事件串行执行，脚本失败记录日志，不打断阅读。

- 接入 `addBookShelf`、`delBookShelf`、`startRead`、`endRead`、`saveRead`、`startShelfRefresh`、`endShelfRefresh`。
- 永久删除使用删除前的图书快照，避免删除后取不到图书而丢失回调。
- `saveRead` 在进度保存时触发，最多每十秒执行一次；这不是后台精确定时器。
- 同时启用 `customButton` 时，详情页和阅读顶部菜单提供书源按钮，支持点击／长按回调，显示执行错误。
- 书名、作者和格式标签接入 `clickBookName/longClickBookName`、`clickAuthor/longClickAuthor`、`clickBookLabel/longClickBookLabel`；阅读顶部书名也可触发对应事件。
- 详情菜单接入 `clickShareBook`、`clickCopyBookUrl`、`clickCopyTocUrl`、`clickCopyPlayUrl`、`clickClearCache`。返回 true 接管操作，false 执行原生分享／复制／清缓存，操作只执行一次。
- 目录／播放地址尚未知时先回调（result 为 null），只有未被接管才请求原生地址，避免一次无关网络失败阻止回调。
- 批量清缓存、归档／恢复和永久删除接入对应回调；书架整批刷新每个源执行一次开始／结束事件，`book/chapter` 为 null。
- `exploreScreen` 解码为发现筛选项，初始化默认值，保存选择并传入发现请求；支持脚本生成筛选配置。

已覆盖本次核查的 Sigma `SourceCallBack` 事件名称；不据此宣称未来分支增加的任意事件会自动触发。`payAction` 的显式确认与执行流程见上表；`ruleReview` 保留模型及元数据。

## 网页脚本与媒体嗅探

- 主文档 GET／POST／HEAD、自定义 DNS、重定向设置直接执行，不再因这些配置预先拒绝请求。
- 主文档通过统一网络层获取，在真实 WebView 中执行 `webJs`；`sourceRegex` 匹配初始媒体 URL 或加载的资源完整 URL。
- GET／HEAD 子资源使用相同 DNS、Cookie、超时和证书策略；移除显式压缩头以保证返回给 WebView 的正文已正确解压。
- 系统 DNS 失败时使用已有书源 DNS 解析能力。与 legado-E／MD3 一致，书源网络默认跳过证书链与主机名校验，网页 SSL 错误直接继续，不再使用域名白名单或确认弹窗；跨域跳转仍不携带显式 Cookie／Authorization。
- HTTP 响应读取期间取消会关闭请求；图片 HTTP 错误保留重试间隔。

网页文档在站点脚本之前安装请求捕获：`fetch`、XHR、POST 表单和 `sendBeacon` 的请求体交给统一网络层，支持 JSON／字符串、URLSearchParams、ArrayBuffer／TypedArray、Blob、multipart FormData；二进制字节与 Content-Type 边界保留。大体积上传目前先缓冲请求体，不是流式代理。跨域请求保留浏览器 CORS 检查，必要时先预检，不把预检失败的 POST 发给站点。取消和关闭页面会清理所属请求与桥接脚本；beacon 不承诺跨页面销毁后继续发送。

同源 iframe 使用文档启动脚本或 HTML 后备注入，异步结果按调用标识返回对应 frame；相对 Java 网络请求以 frame 的 document.baseURI 为基准。srcdoc 通过无凭据的父页面安装入口补桥，opaque sandbox 无法访问该入口。跨域 iframe 不注入含原生能力凭据的 HTML，不授予书源 Java、登录状态或文件能力。

Service Worker 使用进程共享的 AndroidX WebKit 请求回调，并按活动页面路由。页面注册的 worker 脚本注入 fetch 包装，GET／POST 等请求体通过 MessageChannel 交给同一书源页面，再由统一网络层执行；二进制、DNS 覆盖、预检和取消沿用网页请求策略。Worker 控制页面后，FetchEvent 保留原始方法与请求体，站点自己的 respondWith 优先；没有处理器响应时才走统一网络后备，避免重复 POST。注册请求不把内部路由参数发送到站点。已注册 worker 可在同源 WebView 重建后重新接回页面通道；没有活动页面时明确失败，不借其它书源的状态代发请求。未标记的 worker GET／导入资源仅在来源能唯一对应活动会话时接管。

实际边界：这是文档／worker API 捕获，不是修改 Chromium 内核。worker 注册仍要求安全上下文、浏览器允许的 scope 与支持相应接口的 WebView；未经过本桥注册的旧 worker 不会自动改写。跨域 iframe、绕过已包装 API 的代码不保证接管；同步 XHR 的 Blob／FormData 明确报错。旧 WebView 不支持文档启动脚本时使用 HTML 注入，严格 CSP 页面可能阻止此后备方式。WebResourceResponse 无法表达子资源 3xx，禁止跟随的子资源响应保留 Location、以 200 交回；主请求可保留真实 3xx。Android CookieManager 和 Service Worker 注册仍为进程共享实例；书源相关请求统一放宽证书校验，无法可靠验证站点身份。

## 网页 Java 桥

正文执行器、`java.webView`、内容订阅、登录和验证页使用同一套网页桥。在主文档及其同源 frame 启用，跨域 iframe 不获得其能力，离开页面后取消未完成任务。

- `java.ajax/get/post/head/connect`、对应的 `*Await`、`java.run`：网络与规则执行。Await／run 经异步结果通道回调，不占用网页 JavaScript 线程等待网络。
- `setContent/setBaseUrl/getString/getStringList`：正文上下文和选择器解析。
- `java.get/put`、`source.get/put`、source 变量、登录信息及登录头接口：使用持久书源状态。
- 注入 `source`、`rssArticle`，包括 `link/origin` 兼容别名；日志和提示转入应用。
- 回调以字符串／JSON 值传递；没有为网页暴露通用 Java 反射句柄。未实现的桥方法会报告错误，不能将其理解为完整复刻 Legado 的所有 API。

### 网页文件与导航 API

以下能力在网页门面与 `java.run` 中均可使用，脚本库初始化也使用相同的受限接口，提供常用 Base64／Hex／时间／章节名转换助手。

| API | 行为 |
| --- | --- |
| `cacheFile(url, saveTime)` | 返回缓存的文本内容；saveTime 单位秒，跨页面复用，过期后重新获取 |
| `downloadFile(url)` | 经书源请求头、Cookie、DNS 与统一网络层下载二进制，返回虚拟路径 |
| `downloadFile(content, url)` | content 按十六进制解码，不为保存本地内容额外访问站点；识别 URL 选项中的 type |
| `importScript`、`readTxtFile`、`readFile` | 读取远程缓存脚本、本地文本或有符号字节数组；文本可指定编码 |
| `getFile`、`deleteFile`、`getTxtInFolder` | 返回路径／存在／长度等文件门面、删除文件、按名称顺序合并目录文件文本；不返回 java.io.File |
| `startBrowser`、`showBrowser` | 打开原生书源浏览器，保留 source Cookie；支持 HTML、预载脚本及源私有范围内的 savePath |
| `openUrl` | HTTP(S)、应用 scheme 和 URI Intent 经原生确认打开外部应用；保留 MIME 类型，清除传入组件、selector、extras 和授权标志，只启动解析到的外部 exported Activity |
| `addBook` | 选择已安装书源、请求并预览真实书名／作者，确认后加入书架，进入详情或开始阅读；复用已有进度保护逻辑 |
| `startBrowserAwait` | 异步等待用户完成验证，再将 DOM／响应交回调用页面；支持完成后重新请求选项 |
| `unzipFile`、`unrarFile`、`un7zFile`、`unArchiveFile` | ZIP／RAR／7z 按签名识别，解压到源私有目录，返回目录路径而非文件数组 |
| `getZip/Rar/7zStringContent`、对应 `ByteArrayContent` | 支持 HTTP(S)、十六进制内容和本地虚拟路径；按条目名读取，文本可自动检测编码或指定编码，缺失条目返回空文本／null |

每个书源拥有独立的私有目录，返回路径仅在该目录内解释；拒绝路径穿越、设备绝对路径以及对根目录的覆盖／删除。支持清理解压目录，递归删除逐项限定于私有根目录内，不跟随符号链接。以上文件行为对照 2026-11-19 获取的 legado-E（JsExtensions blob `ae537006533f9c2bad277496d3fd98f804d74c9e`）与 MD3（`38bed26759f83c6923c957b3db82fa76ddd5625a`）实现核实。

导航沿用前台要求；浏览器仍只允许一个验证页，外部跳转与加书使用单独的原生确认流程。支持 `legado://import/addToBookshelf?src=...`、对应 yuedu 链接及 bookSource 导入链接；启动时和运行中收到的链接均经相同解析。没有可处理的外部应用或源解析失败时保留错误，不能当作跳转／加书成功。

压缩包复用 `core:archive` 的受限适配器，校验路径、重复条目、大小、CRC 和取消；不创建设备链接或特殊文件，加密、分卷及引擎不支持的压缩方式明确失败。普通 Rhino 规则也接入同一文件／压缩包实现，修正缓存返回内容、Hex 下载及解压返回目录的语义。文件门面仍是有限接口，不提供完整 Java File、任意组件启动、后台应用唤起或未经确认的加书。

## 三类订阅

入口：发现 → 更多 → **订阅与追更**。

| 类型 | 已接入的功能 |
| --- | --- |
| 书源规则订阅 | 沿用现有整包订阅、定期检查、规则基线和冲突预览；删除订阅不删除已导入书源 |
| 独立内容订阅 | RSS／Atom 地址、阅读 JSON 导入／编辑／导出；自定义列表与正文规则、分页、已读、收藏、离线正文、错误提示 |
| 追更下载 | 从在线书架选书、选择是否包含已有章节、开关、仅非计费网络、立即检查；检测换源和用户暂停／取消，新章进入下载链路 |

内容订阅使用独立数据表身份，不能误作书源包导入。支持 `ruleArticles/title/link/description/image/pubDate/content/nextPage`、`singleUrl`、`startHtml`、`jsLib`、动态请求头和登录检测；文章页支持图片／视频、样式、页面脚本与 URL 白黑名单。列表保持源内顺序，加载更多追加到后面；刷新失败不抹掉旧文章，已读、收藏和已缓存正文保留，删除订阅仍能读取已离线文章。

内容订阅增加分类选择和源内搜索，支持 `sortUrl` 的脚本、JSON 分类（name/title + url）及旧式列表；`searchUrl` 接入 key/page 与分页上下文。切换分类／搜索后仅展示当前结果，已读／收藏仍保留。

直接粘贴资讯 RSS／Atom 地址或普通网页地址即可添加：自动区分 feed 与单页网页，也可导入自定义网页列表规则。`startHtml` 可执行规则 JS；`shouldOverrideUrlLoading` 在规则引擎中执行，提供 url/source/rssArticle，返回 true 接管，false 继续原生导航。显式 `cacheFirst=false` 时更新正文，离线时仍可回读旧缓存。

文字／漫画追更按稳定章节 URL（无 URL 时用标题）持久保存下载范围，恢复时继续原范围，不扩成整本；大范围存于私有文件，不受 WorkManager 10 KB 输入限制。音频／视频／文件获取真实资源地址，进入资源下载器，后台调度遵守网络约束。追更检测成功入队后更新已知章节，下载失败在下载管理重试；不保证 DRM 或站点私有协议可下载。

有启用的内容订阅或追更时恢复每小时后台检查，实际运行受系统调度影响；关闭全部项目后停止周期检查。手动打开文章／刷新列表仍可在计费网络执行。

## 验证入口

- `SourceObjectCompatibilityTest`：source Map、登录、嵌套 evalJS、刷新库和发现缓存、动态限速、购买上下文与浏览器返回。
- `BookRuleVariablesTest`：执行规则指纹、排序不丢变量与旧哈希键迁移。
- `JsSourceCacheTest`、`JsResponseCompatibilityTest`：共享缓存、二进制／数值、文件互读、独立 raw 读取及 POST 请求快照。
- `EngineReleaseCompatibilityTest`：实际优化后的 Hilt 应用图调用 source、cache、raw；显式 write/read 两阶段验证进程重启后的磁盘缓存。

- `ReplacementCompatibilityTest`、`ReplaceRuleJsonCompatibilityTest`：范围、顺序、缺省正则、超时与位置映射。
- `BranchSourceCompatibilityTest`、`ContentSourceParserTest`：库、回调、筛选、登录检测、RSS／Atom、正文分页与动态头。
- `SourceHttpCompatibilityTest`、`SourceTlsCompatibilityTest`、`HostRetryTest`、`LanCoverBinaryLimitTest`：请求方法、DNS、重定向、宽松 TLS／跨域凭据隔离、重试和取消。
- `SourcePageBridgeTest`：真实 Chromium 下的 multipart／二进制 XHR／表单 POST、自定义 DNS、文档启动 Java 桥、异步桥接不阻塞 JS、同源 frame／srcdoc 回调与地址基准、跨域／sandbox 隔离、文件字节，以及 worker 二进制 POST、FetchEvent 原始方法／正文、原生后备只发送一次和页面重建后重接；请求地址及 Referer 不向站点泄漏内部路由标记。
- `SourcePageScriptsTest`、`SourcePageFilesTest`：缓存内容返回、过期、Hex 下载、库初始化、文件越界、导航参数与 Rhino 执行一致性。
- `SourceBrowserWorkflowTest`：网页异步导航实际打开原生浏览器，完成验证后返回调用方 JavaScript。
- `SourceNavigationWorkflowTest`：购买确认／取消；网页加书预览、确认入架并进入详情；网页 URI Intent 经原生确认后真正进入外部测试应用，验证未携带秘密 extras／授权标志；拒绝文件与 content 目标。
- `SourceArchiveCompatibilityTest`、`SourceArchiveDeviceTest`、`ZipArchiveEngineTest`：网页与普通规则的 Hex／本地 ZIP、原生 RAR／solid 7z、编码、目录返回、路径穿越、加密和链接拒绝。
- `BookSourceActionsTest`：事件消费、原生后备只执行一次、当前源地址与元数据参数，以及购买去重、仅清目标章缓存与换源保护。
- `MigrationTest`、`ContentSubscriptionsPersistenceTest`：升级保留旧规则，内容已读／收藏／离线与失败保留。
- `ContentArticleOfflineViewTest`：远程 JS 库离线时保留已缓存正文，并显示资源不可用提示。
- `ContentSubscriptionWorkflowTest`：真实界面切换分类、源内搜索与打开正文，验证不同分类结果不混入。
- `FollowDownloadWorkerTest`、`DownloadBookUseCaseTest`：超过 10 KB 的章节集合持久化、实际 Worker 限定下载、漫画资源完整缓存。

测试通过覆盖上述固定样例，不替代真实站点验证。五仓库实际随附书源的联网结果见[在线回归记录](BRANCH_SOURCE_ONLINE_REGRESSION.md)，其中阻断和不适用项目不计为通过。

## 本轮验证记录（2026-11-20）

- JVM：source-engine 全部 172 项，data 相关固定夹具 41 项，app 架构 21 项，共 234 项通过，无跳过。data 范围为 SourceObjectCompatibility、SourcePageScripts、BookRuleVariables、BookSourceActions、BranchSourceCompatibility、AudioContentCompatibility、JsSearchCompatibility、ContentSourceParser、SourceHttpCompatibility、SourceResponseText、ChapterBodyCache。
- legado_api31（emulator-5554）：SourcePageBridge／WebViewSession／WebContentLoader 共 19 项通过；Debug source/cache/raw 冒烟及购买确认／取消 2 项通过。MD3 指定 UA 重载另纳入最新 Rhino／Chromium 回归。
- Debug APK、设备测试 APK、架构检查、相关 Spotless 与 source-engine detekt 通过。data detekt 仍报告既有 40 项，未计为通过；bookinfo detekt 通过。本轮未重新执行全部在线站点及完整 Maestro 套件，联网结论沿用对应专题记录。
- Release 专项使用 -PengineReleaseProbe=true，独立包名 io.shenread.app.engineaudit、调试签名，保留真实引擎 R8 优化；测试专用规则额外保留独立 Hilt 测试图的注入接口／工厂、外部测试调用的 SourceParser 接口与共用 Kotlin、协程、Trace 运行时。此专项覆盖脚本门面，不代表无附加保留规则的生产 APK 完整 UI 验收；默认生产配置不启用这些测试规则。
- Release 结果：独立测试包实际安装成功，source/cache/raw／嵌套脚本／MD3 UA 重载专项 1 项通过；cachePhase=write 通过后 force-stop 仅结束 io.shenread.app.engineaudit，再以 cachePhase=read 启动，新进程正确读回二进制与数值缓存，两阶段各 1 项通过。启动失败及缓存产物错误的旧尝试保留，未计入通过。
- 最终证据目录：artifacts/engine-completion-evidence；设备原始 JUnit 日志在相邻 engine-final-device 目录。
