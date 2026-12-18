# 封面与漫画图片解密

实现日期：2026-11-08。

## 行为

- 封面执行书源 `coverDecodeJs`，漫画正文图片执行 `ruleContent.imageDecode`；未配置脚本时保留原始图片。两项均从原始书源 JSON 读取，导入/导出保持兼容，无数据库 schema 变更。
- 书架、详情、搜索、发现、媒体封面和漫画阅读共用 Coil 图片链路；尚未入库的搜索/发现条目通过书源 URL 获取配置。
- 保留源级请求头（静态 JSON 或 `@js:`）、图片 URL 附带的请求选项、按源隔离的 Cookie；关闭 Cookie 的源不会带入该源 CookieJar。
- 修复书源字符串 `header` 在导入时被重复 JSON 编码的问题；读取已有数据库记录时也会还原，避免防盗链图片拿不到请求头。
- JS 环境注入 `source`、`book`、`src`、`result` 与 `jsLib`。`src` 为解析后的图片 URL；网络封面的 `result` 为 InputStream，漫画和 Base64 data URL 的 `result` 为 byte[]，与旧版主要加载路径一致。返回值必须为非空 byte[]。
- 加入 Hutool crypto 和 Bouncy Castle 运行时依赖，用真实 AES 脚本验证；保留脚本反射所需的源、书籍、桥接和加密类。源与书籍提供旧脚本常用的 `bookSourceUrl`、`bookSourceName`、`getKey()`、`bookUrl` 名称。
- JS、网络和位图解码在后台执行；脚本错误进入图片错误态。封面和漫画均可点击重试，重试绕过旧内存/磁盘缓存。

## 代码落点

- `core:model`：`BookImageRequest`、`PreparedBookImage` 及书源解密字段。
- `core:contracts`：`BookImageRepository`。
- `core:data`：`SourceBookImageRepository` 负责查书源、构建请求、执行解密；二进制请求通过 `HostServices.fetchBytes(RequestSpec)` 保留上下文，HTTP 非成功状态报错。
- `core:source-engine`：图片 URL 可独立绑定；严格脚本求值方法为图片错误提供异常，普通规则的原有容错接口保持不变。
- `core:ui`：Coil Interceptor 在缓存查找前解析当前源配置；Fetcher 读取/保存解密后数据；`BookCover` 提供失败重试。
- `app`：Application 配置全局 Coil 工厂；各页面只传图片、书籍或来源身份。

## 缓存与边界

- 内存与磁盘标识包含图片 URL、来源、用途、规则/JS 库、请求头、Cookie 和稳定书籍身份；敏感请求信息先进行 SHA-256 摘要。读取进度不导致图片缓存频繁失效。
- 同 URL 的不同书源、封面/正文用途、规则或登录态变化不会共享错误结果。配置变化将在下一次图片请求时采用；不会主动刷新已经显示的所有页面。
- 文件、content URI 等本地封面仍使用 Coil 原生加载器。图片脚本解密针对 HTTP 和 Base64 图片。
- 此功能不负责整章漫画资源预下载、按书容量统计或批量清理；已有图片缓存也不等于“全书已离线下载”。
- 兼容性验证使用本地受控图片及 AES 脚本；不代表已遍历所有第三方书源或所有加密算法。

## 验证重点

图片解密回归应覆盖脚本错误、源隔离、缓存、取消和图片实际可解码性。
