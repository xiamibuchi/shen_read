@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package io.shenread.core.epub

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.readium.r2.navigator.epub.EpubNavigatorFragment

/** Keep a logical text target through reflow; never keep a rendered page number as its identity. */
internal class ReadiumNavigationAnchor(
    private val scope: CoroutineScope,
    private val aligned: (EpubNavigatorFragment) -> Unit,
) {
    private var target: EpubLocation? = null
    private var navigator: EpubNavigatorFragment? = null
    private var generation = 0L
    private var located = false
    private var job: Job? = null

    fun begin(value: EpubLocation, owner: EpubNavigatorFragment) {
        cancel()
        if (value.cssSelector.isNullOrBlank() && value.fragments.none { it.isNotBlank() } &&
            value.progression == null
        ) {
            return
        }
        if (value.cssSelector in listOf("body", "html") && value.highlight.isNullOrBlank()) return
        target = value
        navigator = owner
    }

    fun refresh(owner: EpubNavigatorFragment, retained: EpubLocation? = null) {
        if (target == null && retained != null) begin(retained, owner)
        val goal = target ?: return
        if (navigator !== owner) return
        job?.cancel()
        val token = generation
        job = scope.launch {
            val ready = awaitAnchor(owner, goal, token)
            if (ready && generation == token && navigator === owner) {
                located = true
                aligned(owner)
            } else if (generation == token && navigator === owner) {
                // A missing/stale anchor must not suppress ordinary reading progress indefinitely.
                cancel()
                aligned(owner)
            }
        }
    }

    private suspend fun awaitAnchor(owner: EpubNavigatorFragment, goal: EpubLocation, token: Long): Boolean =
        withTimeoutOrNull(ANCHOR_TIMEOUT_MS) {
            var installed = false
            var settled = false
            while (!settled) {
                if (!installed) {
                    installed = owner.evaluateJavascript(EpubNavigationAnchorScript.install(goal, token)) == "true"
                }
                if (installed) {
                    when (owner.evaluateJavascript(EpubNavigationAnchorScript.state(token))?.trim('"')) {
                        "ready" -> settled = true

                        // A writing-mode preference can replace the document while keeping the fragment.
                        "missing" -> installed = false

                        "cancelled", "failed" -> return@withTimeoutOrNull false
                    }
                }
                if (!settled) delay(ANCHOR_POLL_MS)
            }
            true
        } == true

    private companion object {
        const val ANCHOR_TIMEOUT_MS = 4_000L
        const val ANCHOR_POLL_MS = 32L
    }

    /** Suppress intermediate positions; keep the text identity in the eventual persisted locator. */
    fun location(value: EpubLocation): EpubLocation? {
        val goal = target ?: return value
        if (!located || android.net.Uri.decode(value.href.substringBefore('#')) !=
            android.net.Uri.decode(goal.href.substringBefore('#'))
        ) {
            return null
        }
        return goal.copy(
            progression = value.progression,
            totalProgression = value.totalProgression,
            position = value.position,
        )
    }

    fun cancel() {
        generation++
        job?.cancel()
        job = null
        fun clear(view: View?) {
            if (view is WebView) view.evaluateJavascript(EpubNavigationAnchorScript.CLEAR, null)
            if (view is ViewGroup) for (at in 0 until view.childCount) clear(view.getChildAt(at))
        }
        clear(navigator?.view)
        navigator = null
        target = null
        located = false
    }
}
