# 阅读中本地查词

TXT、EPUB 和经转换的 MOBI 正文选词后点击「查词」，在阅读页上方显示释义浮层。释义区可独立滚动，底部的「Bing 搜索」「百度搜索」「文内搜索」始终留在浮层内且不随释义滚动。没有本地释义时仍可使用这三个入口。

应用随包携带 `zh-zh`、`zh-en`、`en-zh` 三本 v4 发布词典，位于 `core/data/src/main/assets/dictionaries/`。首次查词时从 `.dictpack` 解压 SQLite 到应用私有的 `filesDir/dictionaries/<方向>/4/`，核对清单、SQLite 版本、长度和 SHA-256，然后以只读连接精确查询。中文查汉汉和汉英，英文查英汉。读音与释义为纯文本，显示原词形；词形专属的读音不会混到词头读音。查询和解压都在 IO 线程。

联网搜索只在用户点击 Bing 或百度入口时打开浏览器，使用 HTTPS 并只传选中文字。文内搜索直接带入当前图书的搜索面板。

词库维护、发布格式与许可见 [`dictionaries/README.md`](../dictionaries/README.md) 和 [`dictionaries/FORMAT.md`](../dictionaries/FORMAT.md)。更新发布包时应同步提升运行端版本目录及清单校验版本。
