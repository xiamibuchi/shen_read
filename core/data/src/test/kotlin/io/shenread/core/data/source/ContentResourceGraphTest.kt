package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ContentResourceGraphTest {
    @Test fun fullGraphDiscoversStylesScriptsFramesMediaSrcsetAndNestedCssWithoutClaimingDynamicCompleteness() {
        val graph = ContentResourceGraph(true)
        graph.html(
            """<link rel="stylesheet" href="style.css"><script src="app.js"></script>
            <iframe src="frame.html"></iframe><video poster="poster.png"><source src="movie.mp4"></video>
            <img src="one.png" srcset="two.png 2x, three.png 3x"><style>body{background:url(bg.png)}</style>""",
            "https://feed.test/article/",
        )
        graph.css("@import 'extra.css';@font-face{src:url('font.woff2')}", "https://feed.test/article/style.css")
        assertThat(graph.resources.keys).containsAtLeast(
            "https://feed.test/article/style.css",
            "https://feed.test/article/app.js",
            "https://feed.test/article/frame.html",
            "https://feed.test/article/movie.mp4",
            "https://feed.test/article/poster.png",
            "https://feed.test/article/two.png",
            "https://feed.test/article/bg.png",
            "https://feed.test/article/extra.css",
            "https://feed.test/article/font.woff2",
        )
        assertThat(graph.partial).isTrue()
        val seen = mutableSetOf<String>()
        while (true) {
            val next = graph.next() ?: break
            assertThat(seen.add(next.key)).isTrue()
        }
        assertThat(seen).hasSize(graph.resources.size)
    }
}
