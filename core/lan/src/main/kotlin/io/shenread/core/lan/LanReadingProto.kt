package io.shenread.core.lan

import io.shenread.core.contracts.repository.LanReadingNote
import io.shenread.core.contracts.repository.WebProgressState
import io.shenread.core.model.book.ProgressEvent
import io.shenread.core.model.book.ReadingLocator
import io.shenread.protocol.lan.v1.EpubLocation
import io.shenread.protocol.lan.v1.PageViewport
import io.shenread.protocol.lan.v1.ReadingNote

internal fun ReadingLocator.toProto(): io.shenread.protocol.lan.v1.ReadingLocator {
    val value = io.shenread.protocol.lan.v1.ReadingLocator.newBuilder()
        .setRevision(revision).setOffset(offset).setChapterIndex(chapterIndex).setResource(resource)
        .setQuote(
            quote,
        ).setBefore(before).setAfter(after).setEndQuote(endQuote).setEndBefore(endBefore).setEndAfter(endAfter)
    endOffset?.let(value::setEndOffset)
    offsetInChapter?.let(value::setOffsetInChapter)
    pageId?.let(value::setPageId)
    chapterTitle?.let(value::setChapterTitle)
    chapterUrl?.let(value::setChapterUrl)
    sourceKey?.let(value::setSourceKey)
    viewport?.let {
        val wire = PageViewport.newBuilder().setX(it.x).setY(it.y).setZoom(it.zoom)
        it.comicPart?.let { part -> wire.setComicPart(part.name) }
        value.setViewport(wire)
    }
    epub?.let { value.setEpub(it.toProto()) }
    return value.build()
}

internal fun io.shenread.core.model.book.EpubLocation.toProto(): EpubLocation {
    val item = EpubLocation.newBuilder().setHref(href).setMediaType(mediaType).addAllFragments(fragments)
    title?.let(item::setTitle)
    progression?.let(item::setProgression)
    totalProgression?.let(item::setTotalProgression)
    position?.let(item::setPosition)
    cssSelector?.let(item::setCssSelector)
    before?.let(item::setBefore)
    highlight?.let(item::setHighlight)
    after?.let(item::setAfter)
    textOffset?.let(item::setTextOffset)
    return item.build()
}

internal fun io.shenread.core.contracts.repository.WebChapter.toProto(): io.shenread.protocol.lan.v1.ReadingChapter {
    val value = io.shenread.protocol.lan.v1.ReadingChapter.newBuilder().setBook(book.toProto()).setFormat(format)
        .addAllChapters(
            chapters.map {
                io.shenread.protocol.lan.v1.ReadingTocEntry.newBuilder().setIndex(it.index).setTitle(it.title).build()
            },
        )
        .setIndex(index).setText(text).setRevision(revision).setWindowStart(windowStart)
        .setChapterLength(chapterLength).setResumeOffset(resumeOffset).setPageCount(pageCount)
        .addAllSpans(
            spans.map {
                io.shenread.protocol.lan.v1.ReadingTextSpan.newBuilder().setStart(
                    it.start,
                ).setEnd(it.end).setLocation(it.location.toProto()).build()
            },
        )
    basePosition?.let { value.setBasePosition(it.toProto()) }
    html?.let(value::setHtml)
    layoutNotice?.let(value::setLayoutNotice)
    epubHref?.let(value::setEpubHref)
    return value.build()
}

internal fun LanReadingNote.toProto(): ReadingNote {
    val value = ReadingNote.newBuilder().setId(id).setKind(kind).setChapter(chapter).setTitle(title)
        .setOffset(offset).setQuote(quote).setColorIndex(colorIndex).setVersion(version)
        .setJumpable(jumpable).setExact(exact)
    endOffset?.let(value::setEndOffset)
    note?.let(value::setNote)
    locator?.let { value.setLocator(it.toProto()) }
    return value.build()
}

@Suppress("CognitiveComplexMethod") // Each optional locator field must retain its presence independently.
internal fun io.shenread.protocol.lan.v1.ReadingLocator.toModel(): ReadingLocator = ReadingLocator(
    revision, offset, chapterIndex, resource, if (hasEndOffset()) endOffset else null, quote, before, after,
    if (hasOffsetInChapter()) offsetInChapter else null, endQuote, endBefore, endAfter,
    if (hasPageId()) pageId else null,
    if (hasViewport()) viewport.toModel() else null,
    if (hasEpub()) {
        epub.let {
            io.shenread.core.model.book.EpubLocation(
                it.href, it.mediaType, if (it.hasTitle()) it.title else null, it.fragmentsList,
                if (it.hasProgression()) it.progression else null,
                if (it.hasTotalProgression()) it.totalProgression else null,
                if (it.hasPosition()) it.position else null, if (it.hasCssSelector()) it.cssSelector else null,
                if (it.hasBefore()) it.before else null, if (it.hasHighlight()) it.highlight else null,
                if (it.hasAfter()) it.after else null, if (it.hasTextOffset()) it.textOffset else null,
            )
        }
    } else {
        null
    },
    if (hasChapterTitle()) chapterTitle else null, if (hasChapterUrl()) chapterUrl else null,
    if (hasSourceKey()) sourceKey else null,
)

private fun PageViewport.toModel(): io.shenread.core.model.book.PageViewport = io.shenread.core.model.book.PageViewport(
    x,
    y,
    zoom,
    if (hasComicPart()) io.shenread.core.model.comic.ComicPagePart.valueOf(comicPart) else null,
)

internal fun ProgressEvent.toProto(): io.shenread.protocol.lan.v1.ProgressEvent =
    io.shenread.protocol.lan.v1.ProgressEvent.newBuilder().setId(id).setBookKey(bookKey).setDeviceId(deviceId)
        .setDeviceName(deviceName).putAllClock(clock).setLocator(locator.toProto()).setRecordedAt(recordedAt).build()

internal fun io.shenread.protocol.lan.v1.ProgressEvent.toModel(): ProgressEvent {
    require(hasLocator()) { "阅读位置缺失" }
    return ProgressEvent(bookKey, deviceId, deviceName, clockMap, locator.toModel(), recordedAt)
}

internal fun WebProgressState.toProto(): io.shenread.protocol.lan.v1.WebProgressState {
    val value = io.shenread.protocol.lan.v1.WebProgressState.newBuilder()
        .setSessionId(sessionId).setSequence(sequence).setStatus(status).setMessage(message)
        .addAllChoices(choices.map { it.toProto() }).addAllHistory(history.map { it.toProto() })
    current?.let { value.setCurrent(it.toProto()) }
    saved?.let { value.setSaved(it.toProto()) }
    return value.build()
}

internal fun Map<String, Any?>.searchToProto(): io.shenread.protocol.lan.v1.BookSearchResult {
    val value = io.shenread.protocol.lan.v1.BookSearchResult.newBuilder()
        .setScannedChapters((get("scannedChapters") as Number).toInt())
        .setTotalChapters((get("totalChapters") as Number).toInt())
        .setCachedChapters((get("cachedChapters") as Number).toInt())
        .setSkippedChapters((get("skippedChapters") as Number).toInt())
        .setFinished(get("finished") as Boolean).setLimited(get("limited") as Boolean)
    (get("error") as? String)?.let(value::setError)
    (get("searchableChapters") as? Number)?.toInt()?.let(value::setSearchableChapters)
    (get("hits") as? List<*>)?.filterIsInstance<Map<*, *>>()?.forEach { hit ->
        val item = io.shenread.protocol.lan.v1.BookSearchHit.newBuilder()
            .setId(hit["id"] as String).setChapterTitle(hit["chapterTitle"] as String)
            .setExcerpt(hit["excerpt"] as String).setMatchStart((hit["matchStart"] as Number).toInt())
            .setMatchEnd((hit["matchEnd"] as Number).toInt()).setLocator((hit["locator"] as ReadingLocator).toProto())
        (hit["webOffset"] as? Number)?.toLong()?.let(item::setWebOffset)
        value.addHits(item)
    }
    return value.build()
}
