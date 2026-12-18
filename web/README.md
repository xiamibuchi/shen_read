# 神羊阅读网页客户端

网页随 Android APK 打包，由手机的局域网 HTTP 服务提供。运行时不依赖 CDN 或云端账号。HTTP 仅用于可信局域网，通过手机确认（若手机设置了配对密码则输入该密码）建立持久配对；配对成功即可使用全部阅读、管理、设备及互传功能。

```powershell
corepack pnpm install --frozen-lockfile
corepack pnpm --filter shenread-web build
corepack pnpm --filter shenread-web test:progress
corepack pnpm --filter shenread-web test:transfers
corepack pnpm --filter shenread-web test:reader
```

以上命令在仓库根目录运行，使用 Node.js 24 和 Corepack。构建输出在
`core/lan/build/generated/webAssets/lan-web`，由 Gradle Variant 资源接口装入 APK。

## 演示数据预览

在项目根目录运行 `node tools/testing/preview-lan-web.mjs`，打开 http://127.0.0.1:18766/。首次或修改网页后先执行 `corepack pnpm --filter shenread-web build`；页面使用本机示例数据，不连接手机，也不会保存修改。

## 代码职责

- `api.ts`：同源鉴权请求、限时取消及错误说明。
- `web-theme.ts`：全站主题状态、浏览器持久化与跨标签同步；管理页右上角和阅读外观共用同一选择，并沿用旧的阅读主题偏好。
- `hooks.ts`：保留配对的重连、只在可见时检查会话与任务，隔离取消请求的迟到结果。
- `Pairing.tsx`：首次配对，403／断网不会自动清空配对或反复发起新配对。
- `Bookshelf.tsx`：真实书架分页、搜索、分组文件夹、继续阅读、封面、移出书架和导出入口；顶层显示分组文件夹与未分组图书，搜索覆盖全书架，进入文件夹后搜索限于当前分组。
- `Sources.tsx`：JSON 编辑、导入预览、批量操作、检查和规则调试；只把规则作为文本呈现。
- `Transfers.tsx`：逐块 SHA-256、缺块恢复、显式导入预览／确认及流式下载链接。
- `Reader.tsx`／`ReaderSearch.tsx`：段落接续、键盘按屏翻页、目录、书内搜索及浏览器独立外观。
- `FixedPageReader.tsx`：本地 PDF／AZW4 与漫画复用文字书的工具栏和面板，提供跳页、缩放与页级接续；漫画支持相邻页预读、左右翻页与连续条漫，条漫只保留视口附近的图片资源。
- `ReaderNotes.tsx`：手机持久化的书签／批注，选文或当前段落新增，版本冲突保留草稿。
- `EpubFrame.tsx`：安全图文 HTML 的 opaque-origin iframe，独立滚动、键盘和经过令牌验证的段落消息。
- `useWebProgress.ts`／`ProgressPanel.tsx`／`progress-store.ts`：因果会话、持久待写队列、跨标签原子领取、幂等重试、冲突与历史选择。
- `useEvents.ts`：当前可见页面的一条 WebSocket 变化订阅；隐藏断开，750 ms 固定窗口合并刷新，游标过期重取页面快照。

## 接口与配对

结构化 HTTP 请求、响应和错误使用 `application/x-protobuf`，消息定义位于 `protocol/lan/`。封面、EPUB 资源及文件分块仍按原始字节传输；事件通过 Protobuf WebSocket 发送。旧网页标签页需刷新以加载随 APK 提供的新客户端。

`GET library/session` 恢复设备会话。所有业务接口统一检查是否已配对，不按操作划分权限。已配对浏览器可直接使用全部功能；手机仍可断开会话、撤销单个或全部配对。网络错误和一次 401 保留已加载的阅读正文与选中位置，先尝试恢复短会话，已撤销时才要求重新配对。

书架使用 `library/books` 分页、`library/groups`、`library/book/update`、`library/book/remove`、`library/groups/create`。 浏览器按手机和配对身份缓存各筛选分页；手机为完整分页快照计算版本，网页携带版本请求，相同时只返回确认。版本包括列表内容和分页信息，不是全书架或分组版本；手机仍需生成当前分页，分组仍单独请求。书源使用 `sources`、`sources/detail`、`sources/save`、`sources/batch`、`sources/import/preview`、`sources/import/commit`、`sources/export` 及 `sources/check`／`sources/debug`／`sources/tasks`。

网页「传输与导入」可生成并下载全书架备份；导入时先选择「全书架备份 .zip」，上传校验后预览并确认恢复。书架备份包含整理信息和本地图书，网络书不附带正文；恢复合并数据并保留已有阅读进度。

传输使用 `transfers/exports`、`transfers/receive`、任务 `chunks/{index}`、`verify`、`preview`、`commit`、`cancel`、`download`。清单包在 `{manifest}` 中；提交包为 `{previewId,decision}`。上传文件仅逐块读入内存；大文件下载交给手机的流式接口，避免在浏览器合并整本 Blob。`@noble/hashes` 在普通 HTTP 上计算摘要，不依赖安全上下文中的 `crypto.subtle`；UUID 使用 `crypto.getRandomValues`。

阅读保留 `library/read` 和显式 `library/handoff`。搜索调用 `library/search?id=&q=&chapter=`（chapter 可省略），消费 `BookSearchResult`；命中的 `webOffset` 用于网页定位，缺少可靠 EPUB 偏移时明确只打开所在章节。外观、待手动交接的章节位置保存在此浏览器站点存储中，HTTP Cookie 为主机级，浏览器站点存储按来源隔离。

书签／批注使用 `library/notes?id=&chapter=&revision=` 及 `library/notes/create|update|delete`，已配对即可操作。更新和删除提交完整标记的 `version` 与 `bookVersion`，手机事务内校验正文及身份后才写入。

自动接续使用 `library/{id}/progress/open`、`GET/POST library/{id}/progress` 和 `progress/choose`。实际阅读动作约 1.5 秒合并；不可变待确认请求及后续最新动作存入 IndexedDB，按手机 `hostId`、配对者 `id`、图书、标签会话隔离。开书、外观变化和远端通知不会生成阅读动作。网络重试沿用原 requestId／sequence／内容，候选选择先确认待写动作并核对当前候选集合。关闭自动接续保留队列并提供原手动交接。正文或来源改变而拒绝旧请求时，可显式建立新会话，旧记录继续保留。

变化通知使用 `/api/v1/events/ws` WebSocket，订阅条件和 `{cursor,reset,changes:[{topic,bookIds}]}` 以 Protobuf 二进制消息传输。通知只含变化标记；书架／书源刷新当前分页与分组，阅读页刷新当前书的进度及已展开的标记列表。有新位置或冲突时显示接续入口，正文和滚动位置不变。推送恢复或标签页回到前台会主动校对；推送不可用时每 15 秒检查一次，未确认写入另行重试。内容变化显示重新打开入口，进度变化不导致书架重排。

## 当前边界

前端不伪造数据或导入成功回执。接口联调和 Android／真实浏览器验收由主任务记录，网页构建只证明 TypeScript 与资源构建通过。原有 `tools/testing/preview-lan-web.mjs` 是示例数据界面预览，不能替代真实手机接口验收。

网页右上角将连接状态和图标式主题选择合为一个悬浮小面板，管理页侧栏贴左、内容独立居中，选中项不加左侧边线。书架移除批量选择、分组下拉和编辑图书入口，图书菜单提供继续阅读。阅读页采用固定书名栏和翻章栏，正文使用浏览器滚动条；EPUB 连续阅读的内容高度和阅读视口通过经过身份校验的容器消息同步，按屏模式保留容器分页。宽屏右侧显示图标工具栏，悬停或键盘聚焦时显示提示；窄屏显示底部图标栏。目录、搜索、书签批注、外观和接续放入按需打开的面板。

网页支持 TXT／网络文字及安全 EPUB 图文阅读；EPUB 按受检清单读取原始 XHTML、包内 CSS、字体、图像、SVG 与公式，通过独立 opaque 容器净化呈现。作者脚本、外网资源或嵌入对象不执行，复杂或超限章节按后端回执降级并说明。电脑独立离线书库不在当前范围。首次因果会话尚未建立时仅保留本页位置，成功连接后可显式保存；不把未建立基线的离线动作冒充为新决定后的正常动作。Node 队列测试覆盖原子领取、稳定重试、旧回执隔离、身份隔离及选择顺序，不能替代真实多标签／手机并发验收。

随包使用帮助见 `public/help.html`，由网页底部“连接与使用帮助”打开。
