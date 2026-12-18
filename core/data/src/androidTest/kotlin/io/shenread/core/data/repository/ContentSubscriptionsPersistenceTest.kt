package io.shenread.core.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.shenread.core.data.source.ContentSourceParser
import io.shenread.core.database.ShenReadDatabase
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContentSubscriptionsPersistenceTest {
    @Test fun imageArticleOfflineAssetsAreReadableAndMissingImagesAreReported() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val bitmap = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
        val bytes = java.io.ByteArrayOutputStream().use { stream ->
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
            stream.toByteArray()
        }
        bitmap.recycle()
        var fail = false
        val images = object : io.shenread.core.contracts.repository.BookImageRepository {
            override suspend fun prepare(request: io.shenread.core.model.source.BookImageRequest) =
                io.shenread.core.model.source.PreparedBookImage(request, null, null, request.url, emptyMap(), "fixture")
            override suspend fun load(image: io.shenread.core.model.source.PreparedBookImage): ByteArray {
                if (fail) throw java.io.IOException("图片不可用")
                return bytes
            }
        }
        val assets = io.shenread.core.data.source.ContentOfflineAssets(context, images)
        val id = ContentSourceParser.key("offline-fixture", "image-article")
        val article = io.shenread.core.model.source.SubscriptionArticle(
            id,
            "https://feed.test",
            "图片",
            "https://feed.test/article",
            content = "/image.png",
            type = 1,
        )
        try {
            val complete = assets.save(article, emptyMap())
            assertEquals("IMAGES", complete.first)
            assets.intercept(id, "https://feed.test/image.png")!!.data.use { assertArrayEquals(bytes, it.readBytes()) }
            fail = true
            val partial = assets.save(article.copy(content = "/missing.png"), emptyMap())
            assertEquals("PARTIAL", partial.first)
        } finally {
            assets.clear(id)
        }
        assertNull(assets.intercept(id, "https://feed.test/image.png"))
    }

    @Test fun categoriesFavoritesHistoryAndImportPreferencesAreIndependent() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ShenReadDatabase::class.java,
        ).build()
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                val title = if (spec.url.endsWith("/tech")) "科技" else "新闻"
                return HttpResult(spec.url, spec.url, "<li><a href='/shared'>$title</a></li>", 200)
            }
        }
        try {
            val repo = RoomContentSubscriptions(db, ContentSourceParser(host), Dispatchers.IO)
            repo.import(
                """{"sourceUrl":"https://feed.test","sourceName":"资讯","ruleArticles":"li","ruleTitle":"a@text","ruleLink":"a@href"}""",
            )
            val source = repo.observeSources().first().single()
            repo.save(source.copy(group = "技术", order = 7, autoUpdate = false, pinned = true, intervalHours = 6))
            val news = io.shenread.core.model.source.ContentQuery(categoryUrl = "/news")
            val tech = io.shenread.core.model.source.ContentQuery(categoryUrl = "/tech")
            repo.refreshQuery(source.sourceUrl, news)
            val id = repo.observeQuery(source.sourceUrl, news).first().single().id
            repo.markRead(id, true)
            repo.star(id, true)
            repo.position(id, 0.6f)
            repo.favoriteGroup(listOf(id), "稍后阅读")
            repo.refreshQuery(source.sourceUrl, tech)
            assertEquals(id, repo.observeQuery(source.sourceUrl, news).first().single().id)
            assertEquals(id, repo.observeQuery(source.sourceUrl, tech).first().single().id)
            val article = repo.article(id)!!
            assertTrue(article.read)
            assertTrue(article.starred)
            assertEquals(0.6f, article.scrollFraction)
            assertEquals("稍后阅读", article.favoriteGroup)
            assertTrue(article.lastReadAt > 0)
            repo.import(source.rawJson)
            val updated = repo.observeSources().first().single()
            assertEquals("技术", updated.group)
            assertEquals(7, updated.order)
            assertFalse(updated.autoUpdate)
            assertTrue(updated.pinned)
            repo.clearHistory(listOf(id))
            assertEquals(0L, repo.article(id)!!.lastReadAt)
            assertTrue(repo.article(id)!!.starred)
        } finally {
            db.close()
        }
    }

    @Test fun refreshAndReopenRetainReadStarsOfflineBodyAndFailuresNeverEraseArticles() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ShenReadDatabase::class.java,
        ).build()
        var fail = false
        val host = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                if (fail) throw java.io.IOException("离线")
                val body = if (spec.url.endsWith("/one")) {
                    "<article>离线正文</article>"
                } else {
                    "<rss><channel><item><title>资讯</title><link>https://feed.test/one</link></item></channel></rss>"
                }
                return HttpResult(spec.url, spec.url, body, 200)
            }
        }
        try {
            val parser = ContentSourceParser(host)
            val repo = RoomContentSubscriptions(db, parser, Dispatchers.IO)
            assertEquals(
                1,
                repo.import(
                    """{"sourceUrl":"https://feed.test/rss","sourceName":"资讯源","custom":"保留","cacheFirst":false}""",
                ),
            )
            repo.refresh("https://feed.test/rss")
            val article = repo.observeArticles("https://feed.test/rss").first().single()
            repo.markRead(article.id, true)
            repo.star(article.id, true)
            assertTrue(repo.loadArticle(article.id).content.orEmpty().contains("离线正文"))
            repo.refresh("https://feed.test/rss")
            val reopened = RoomContentSubscriptions(db, parser, Dispatchers.IO)
            assertTrue(reopened.article(article.id)!!.read)
            assertTrue(reopened.article(article.id)!!.starred)
            assertTrue(reopened.export().contains("保留"))
            fail = true
            try {
                reopened.refresh("https://feed.test/rss")
                org.junit.Assert.fail("必须报告失败")
            } catch (
                _: java.io.IOException,
            ) { }
            assertEquals(1, reopened.observeArticles("https://feed.test/rss").first().size)
            assertEquals("离线", reopened.observeSources().first().single().error)
            assertTrue(reopened.loadArticle(article.id).content.orEmpty().contains("离线正文"))
            reopened.remove("https://feed.test/rss")
            assertTrue(reopened.observeSources().first().isEmpty())
            assertTrue(reopened.loadArticle(article.id).content.orEmpty().contains("离线正文"))
        } finally {
            db.close()
        }
    }
}
