# 原始音频书源修复与站点对照（2026-11-20）

本轮继续使用 [YCK 1340 合集](https://www.yckceo.com/yuedu/shuyuans/content/id/1340.html) 的原始 26 条音频源，不改写其搜索、目录或正文规则。本轮增加多关键词、前 8 本和前三个非付费／VIP 章节的采样；与下述历史基线不是同一测试策略。

## 1340 合集基线

2026-11-20 在相同关键词、超时和并发下复跑 601 条原始规则，JS 修复前后可提取搜索或发现结果的分别为 131 和 133 条；
音频完整解析到地址均为 1／26，严格诊断中的六处 `key`／`put` 绑定问题降为零。
荔枝 FM 在 API 31 模拟器的新版 Media3 回执记录 `decodedPlayback=true`、2138 ms 及 101 个音频缓冲，只覆盖该样例的起播。
站点随时变化，搜索成功、解析出地址与实际解码必须分别统计；净增结果不能全部归因于代码修复。

批量复跑使用 `:core:data:testDebugUnitTest --tests '*SourceImportValidationRunTest'`，指定
`SOURCE_CHECK_INPUT`、`SOURCE_CHECK_OUTPUT`、`SOURCE_CHECK_STAGES`（`search` 或 `full`）；严格诊断加 `SOURCE_CHECK_STRICT_JS=true`。
原始快照与复跑目录分别为历史本机产物中的 `yck-audio-corpus/20261120T020019-b032a536/sources-original.json`
和 `js-branch-final/20261120T024346-55a94cac/`。

## 已确认并修复的引擎问题

| 缺口 | 实际影响与修复 |
| --- | --- |
| 混合 JS／JSON 列表流水线 | `<js>…</js>$.[*]` 曾被当成 CSS；现在逐段执行，列表对象保留为可供旧脚本读取的 Map |
| JSON 默认模式与模板 | 补齐裸字段／路径、`$.[*]`、单花括号 JSON 插值；带查询模板的相对地址不再误判为 XPath |
| URL JS 与分页 | 分页只处理 JS 外部；JS 输出替换当前结果，`@result` 可显式复用，避免重复拼接 URL |
| `@put` 和书籍变量 | `@put:{book:id}` 现在求值 `id`；搜索／发现变量按源、规则版本和书籍地址隔离，传到详情、目录和正文；生产会话保存到本地，探针用有界内存 |
| JS 帮助方法 | 补齐 `md5Encode`／`md5Encode16`、当前内容上的 `java.getString`／`getStringList`；嵌套调用恢复父层 `result` |
| 响应 Cookie | CookieJar 关闭时仍能从当前响应取得 Set-Cookie，不强行启用持久 Cookie |
| URL `type` | 对齐 Legado：非空 `type` 表示返回原始字节的十六进制文本；同时覆盖 data URI、HTTP 与请求重放。酷我依赖此链路 |
| URL `webView` | 按分支的真值语义处理；不能简单用 Boolean 解析把 `webView:“true”` 判成 false |
| 浏览器异步结果 | JS 返回 null 时在总超时内继续求值；使用主线程 Handler，避免未附着 WebView 的视图任务不执行 |
| 浏览器媒体就绪与页面地址 | `audio@src`／`video@src` 等待有效 HTTP 媒体而非播放器初始 `about:blank`；正文响应保留实际响应 URL，避免以 `about:blank` 解析相对地址 |
| 目录批量页 | 一次返回多个后续页时各访问一次，不在每个批量页重跑“生成全部页”脚本；普通单页翻页保留 |
| 空音频正文规则 | 直接采用章节媒体地址，保留章节自己的请求头 |
| HTML 编码 | BOM、HTTP charset、HTML meta charset、请求 charset、UTF-8 依次处理，避免 GB2312 站点乱码 |
| 播放请求头 | 缓存和播放保留逐集请求头，下一集不覆盖当前集的头 |
| 媒体地址合法性 | 使用实际网络请求同款 HttpUrl 解析，避免 Java URI 把浏览器可接受的方括号路径错误丢弃 |
| 广播 HLS／TS | 小米／蜻蜓广播声明了没有实际视频数据的 H264 轨道，导致 Media3 等待轨道信息；纯音频 HLS 忽略 H264，视频播放仍使用原策略 |

## 原始源与站点证据

同名喜马拉雅按源地址区分；“样例失败”不表示整个站点不可用。JVM 探针不提供真实 WebView；酷我需另看设备回执。

| 源 | 当前证据 |
| --- | --- |
| 五丁 | 原始规则搜索、目录、MP3 地址及设备实际解码通过 |
| 荔枝 FM | 原始规则与 MP3 实际解码回归通过；样例为搜索返回的节目，不据此认定是小说原著 |
| 喜马拉雅 `https://www.ximalaya.com` | 取得 313 章，修复批量目录后的首个免费音频实际解码通过 |
| 潇社音乐 | 保存的 JSON 搜索变量此前丢失；修复后取得章节及 MP3，实际解码通过 |
| 小米 FM | 发现页 27 类；浙江之声首个广播在修复 TS 轨道等待后实际解码通过 |
| 酷我音乐 | 修复字节 Hex／Cookie／WebView 后，设备搜索返回 30 条、首项 24 集，首集实际解码通过 |
| 猫耳音乐、猫耳听书、猫耳 FM、猫耳有声 | 多个样例前三个目录为空，后续“魔盒”可取目录与 HLS。实际清单含 SAMPLE-AES、FairPlay 和 Widevine，设备音轨支持码为 `FORMAT_UNSUPPORTED_DRM`；原源没有授权播放链路，不能把清单可访问计为解码成功 |
| 两条旧喜马拉雅 `http://search.ximalaya.com`／`…已校验` | 搜索恢复 20 条；正确专辑 ID 直接请求原目录接口仍返回 ret=11、“亲，请求参数出错啦”，不是原先 URL 变量错误的延续 |
| 哔哩哔哩听书 | 修复标签被分页破坏后，备用关键词能返回 6 条和目录；原源取流服务返回 `-1 解析失败`，这些样例仍未取得媒体 |
| 番茄听书 | 搜索已恢复，样例详情请求 `api.jxbhmy.com` 返回 403；不能记为可播放 |
| 懒人听书 | 对照请求有数据；加入原源声明的请求头后返回 apiStatus=485、需要登录。保留原头，不自动删除或替换用户登录条件 |
| 网易音乐 | 接口返回 -462、“请完成验证操作”；需要站点验证 |
| 听蛙 | 网站页面明确声明已正式关闭 |
| 听友在线、有声听书吧 | 当前站点用途／数据结构已变化，旧选择器或 NUXT `searchResults` 不匹配；不继续播放与原用途无关的页面内容 |
| 有声听书网 | 原 API 404；需更新源端点 |
| 清沫电台 | 采样的第一个发现分类 404，尚未证明所有分类均不可用 |
| 书音 M、枫叶 | 分别为 403、502；访问或服务端问题，未断言永久失效 |
| 六月听书、听书网① | 分别连接失败、超时；保留为未确认的网络阻断 |
| 天天评书 | 搜索、365 章目录、真实网页异步生成音频和方括号路径提取均已恢复。实际播放阻断于 CDN `play01.pingshu8.xyz` 的 DNS：设备 UnknownHost，Google／Cloudflare 的 A、AAAA 查询均为 SERVFAIL（status=2）。当前为站点域名解析阻断，未判定永久失效 |

## 播放验收口径

在 `emulator-5554`／`legado_api31`／API 31 上运行 `LiveSourceAudioPlaybackTest`，重新执行原始规则，使用应用同款网络与 Media3 媒体源适配。静音输出，必须同时满足位置推进至少 2 秒、真实播放时间至少 2 秒和音频渲染缓冲数大于 0。直播不能仅凭默认起播位置判为通过；DRM 清单和仅有 HTTP 200 也不算通过。

已通过样例：五丁 110 个缓冲、荔枝 105 个、喜马拉雅 56 个、潇社 102 个、小米直播 64 个、酷我 100 个。范围均为样例开头约 2 秒，不包括整集播完、后台服务 UI、所有节目和付费章节。

JVM 采样中 9 条记录拿到媒体／清单，真实 WebView 另恢复酷我和天天评书地址，共 11 条源记录完成样例地址提取；其中仅上述 **6 条**确认实际解码。4 条猫耳记录的采样为同一 DRM 媒体，天天评书为 CDN DNS 阻断，均不计播放成功。

## 固定验证

- 引擎单测 **170 项**、相关数据单测 **27 项**、架构 **21 项**，合计 **218 项**通过，无跳过。
- 真实 WebView 固定设备回归 **6 项**通过：并发隔离、延迟 JS、异步音频由 `about:blank` 转为有效相对地址、请求方法／DNS、媒体嗅探、取消 Cookie 隔离。
- Debug APK、设备测试 APK 构建通过。source-engine、data、reader 的 Spotless 与引擎 detekt 通过。
- data detekt 保留 **40 项**既有问题（本地出版物仓库、DNS 解析和旧导入探针）；reader detekt 保留 **29 项**既有问题（视频界面和弹幕）。这些门禁不记为通过，没有为本次任务放宽规则。
- 在线探针、设备播放与固定夹具分别记录结果，未把 JVM 无 WebView 的酷我失败当成站点故障，也未把 DRM 清单 200 当成解码通过。

## 复现与保留

所有目录位于 `artifacts/`，原始输入仍为 `yck-audio-corpus/20261120T020019-b032a536/sources-audio.json`。原合集 SHA-256 为 `2c484eddba2fc2671b77afd641be85b516c182e001a04c888abd714a03c89340`。

- `audio-original-final/`：26 条原始源的多候选 JVM 采样，9 条记录取得可访问的媒体／清单；不包含真实 WebView 酷我播放。逐条响应仅记录业务码、字段结构和地址的非查询部分。
- `audio-device-final/`、`audio-verified-playback/`：MP3／AAC 实际解码，以及猫耳 DRM、小米旧版阻断的失败证据。
- `audio-web-sources/`：酷我实际解码回执及天天评书失败回执。
- `audio-radio-device/`：修复后小米广播的解码回执。
- `audio-ts-control/`：ffprobe 独立确认广播媒体含 AAC 和空信息 H264 声明，辅助区分站点断流与 Media3 轨道等待。
- `audio-poll-device/`：延迟 JS 与并发 WebView 固定设备回归。
- `audio-player-ready-device/`：6 项最终 WebView 固定回归；旧天天评书失败保留用于对比。
- `audio-pingshu-playback/`：最终天天评书地址提取成功、CDN DNS 阻断的设备回执。
- `audio-release-check/`：218 项固定回归、格式检查、引擎静态检查和最终 Debug APK 构建。
- `audio-evidence-final/20261120T045354-e45fa66a/`：最终测试 XML、32 份任务日志、复现脚本、DNS 对照和保留说明；早期 URI 异常中的签名查询值已脱敏。

在线探针显式设置 `REMAINING_AUDIO_INPUT`、`REMAINING_AUDIO_OUTPUT`，运行 `:core:data:testDebugUnitTest --tests '*RemainingAudioSourcesTest'`。保留成功和失败产物用于后续比较，不按目录年龄自动清理。
