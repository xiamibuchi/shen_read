# These Gson records are persisted on disk and exchanged in TXT backups.
# Their field names and reflective constructors must survive R8 and app upgrades.
-keep class io.shenread.core.data.localbook.TxtManifest { *; }
-keep class io.shenread.core.data.localbook.LocalBookBackup$Snapshot { *; }
-keep class io.shenread.core.model.book.ReadingLocator { *; }
-keep class io.shenread.core.data.download.AssetSourceSnapshot { *; }
-keepclassmembers class io.shenread.core.data.source.ContentMediaBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class io.shenread.core.model.book.PageViewport { *; }
-keep class io.shenread.core.model.book.EpubLocation { *; }
-keep class io.shenread.core.model.book.LocalChapterIndex { *; }
-keep class io.shenread.core.model.book.TextBlockIndex { *; }
-keep class io.shenread.core.database.entity.BookEntity { *; }
-keep class io.shenread.core.database.entity.BookshelfEntryEntity { *; }
-keep class io.shenread.core.database.entity.BookGroupEntity { *; }
-keep class io.shenread.core.data.repository.ShelfManifest { *; }
-keep class io.shenread.core.database.entity.LocalDocumentEntity { *; }
-keep class io.shenread.core.database.entity.ReadingPositionEntity { *; }
-keep class io.shenread.core.database.entity.BookmarkEntity { *; }
-keep class io.shenread.core.database.entity.HighlightEntity { *; }

# Image scripts reflect on source/book properties and Hutool crypto helpers.
-keep class io.shenread.core.model.source.BookSource { *; }
-keep class io.shenread.core.model.source.BookSource$* { *; }
-keep class io.shenread.core.model.book.Book { *; }
-keep class io.shenread.core.model.book.BookChapter { *; }
-keep class io.shenread.core.data.source.ScriptChapter { *; }
-keep class io.shenread.engine.js.JsBridge { *; }
-keep class io.shenread.engine.js.JsResponse { public *; }
-keep class io.shenread.engine.js.JsSourceCache { public *; }
-keepclassmembers class io.shenread.engine.js.JsSourceCache$Entry { <fields>; }
# StrResponse-compatible raw response access is invoked by scripts, outside R8's call graph.
-keepclassmembers class okhttp3.Response { public *; }
-keepclassmembers class okhttp3.Request { public *; }
-keepclassmembers class okhttp3.HttpUrl { public *; }
-keepclassmembers class okhttp3.Headers { public *; }
-keepclassmembers class okhttp3.ResponseBody { public *; }
-keepclassmembers class okhttp3.RequestBody { public *; }
-keep class io.shenread.engine.js.JsSourceFile { public *; }
-keep class io.shenread.engine.js.JsBridge$CookieApi { *; }
-keep class cn.hutool.crypto.** { *; }
-keep class cn.hutool.core.codec.** { *; }
-keep class cn.hutool.core.util.** { *; }
-dontwarn cn.hutool.**
-keep class org.bouncycastle.jce.provider.** { *; }
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.bouncycastle.pqc.jcajce.provider.** { *; }

# Versioned single-book archive wire format. Names are retained across release builds.
-keep class io.shenread.core.data.repository.BookReadingArchive { *; }
-keep class io.shenread.core.database.entity.BookChapterEntity { *; }
-keep class io.shenread.core.model.book.ChapterSourceOverride { *; }

# Public discovery script bindings are looked up by Rhino reflection.
-keep class io.shenread.core.data.source.ExploreInfoMap { *; }
-keep class io.shenread.core.data.source.ExploreSource { *; }
-keep class io.shenread.core.data.source.SourceScriptApi { public *; }
-keep class io.shenread.engine.js.RuntimeSource { public *; }

# Chromium method names, Rhino page APIs and persisted subscription JSON are reflection contracts.
-keepclassmembers class io.shenread.core.data.source.SourcePageTransport$Gateway {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class io.shenread.core.data.source.PageScriptApi { public *; }
-keep class io.shenread.core.data.source.PageScriptUtilities { public *; }
-keep class io.shenread.core.data.source.PageFileValue { public *; }
-keep class io.shenread.core.model.source.SubscriptionArticle { *; }
-keep class io.shenread.core.model.source.DownloadSubscription { *; }

# LAN progress journal and durable idempotency receipts are read through Gson.
-keep class io.shenread.core.data.repository.WebProgressJournal { *; }
-keep class io.shenread.core.data.repository.WebProgressTab { *; }
-keep class io.shenread.core.data.repository.WebProgressTarget { *; }
-keep class io.shenread.core.data.repository.WebProgressReceipt { *; }
-keep class io.shenread.core.contracts.repository.WebProgressState { *; }
-keep class io.shenread.core.contracts.repository.LanProgressBook { *; }
-keep class io.shenread.core.contracts.repository.LanProgressLink { *; }
-keep class io.shenread.core.contracts.repository.LanProgressSnapshot { *; }
-keep class io.shenread.core.model.book.ProgressEvent { *; }

# Domain consent must retain stable field names across optimized app updates.
-keep class io.shenread.core.data.repository.SourceDnsPolicy { *; }

# Persisted checks and LAN diagnostics use stable Gson field names in optimized builds.
-keep class io.shenread.core.data.source.SourceCheckSummary { *; }
-keep class io.shenread.core.data.source.SourceCheckResult { *; }
-keep class io.shenread.core.data.source.SourceStageResult { *; }
-keep class io.shenread.core.data.source.SourceDebugResult { *; }
