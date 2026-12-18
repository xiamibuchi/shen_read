package io.shenread.core.comic

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.settings.ComicPageMode
import io.shenread.core.model.settings.ComicSpreadMode
import org.junit.Test

class ComicProgressNavigationTest {
    @Test fun explicitHalfWinsAtTheSharedSeamInBothReadingDirections() {
        ComicReadingDirection.entries.forEach { direction ->
            val groups = comicSpreads(3, mapOf(1 to 2f), splitSettings(direction))
            listOf(ComicPagePart.LEFT, ComicPagePart.RIGHT).forEach { part ->
                val index = groups.spreadForSource(1, PageViewport(x = .5f, comicPart = part))
                assertThat(groups[index]).containsExactly(ComicPanel(1, part))
            }
        }
    }

    @Test fun singleDoubleAndContinuousRoundTripsKeepTheSameHalf() {
        ComicReadingDirection.entries.forEach { direction ->
            val split = splitSettings(direction)
            val splitGroups = comicSpreads(6, mapOf(2 to 2f), split)
            listOf(ComicPagePart.LEFT, ComicPagePart.RIGHT).forEach { part ->
                val panel = ComicPanel(2, part)
                val initial = ComicProgress(0, 2).displayed(panel, PageViewport())
                val modes = ComicLayoutMode.entries.map { split.copy(layout = it) } +
                    split.copy(pageMode = ComicPageMode.DOUBLE)
                modes.forEach { mode ->
                    val groups = comicSpreads(6, mapOf(2 to 2f), mode)
                    val group = groups[groups.spreadForSource(2, initial.viewport)]
                    val restoredPanel = group.single { it.sourceIndex == 2 }
                    val updated = initial.displayed(restoredPanel, PageViewport(y = .7f))
                    val back = splitGroups[splitGroups.spreadForSource(updated.itemIndex, updated.viewport)]
                    assertThat(back).containsExactly(panel)
                    assertThat(updated.itemIndex).isEqualTo(2)
                }
            }
        }
    }

    @Test fun forwardAndBackwardCommandsVisitEveryHalfAndDoNotSkipTheNextPage() {
        ComicReadingDirection.entries.forEach { direction ->
            val groups = comicSpreads(4, mapOf(1 to 2f, 3 to 2f), splitSettings(direction))
            var current = ComicProgress(0, 0)
            val visited = mutableListOf(ComicPanel(0))
            while (true) {
                current = current.step(groups, true) ?: break
                visited += groups[groups.spreadForSource(current.itemIndex, current.viewport)].single()
            }
            assertThat(visited).containsExactlyElementsIn(groups.flatten()).inOrder()
            assertThat(current.step(groups, true)).isNull()
            groups.dropLast(1).reversed().forEach { expected ->
                current = requireNotNull(current.step(groups, false))
                assertThat(groups[groups.spreadForSource(current.itemIndex, current.viewport)]).isEqualTo(expected)
            }
            assertThat(current.step(groups, false)).isNull()
        }
    }

    @Test fun doublePageCommandsRespectCoverAndWideSpreads() {
        val groups = comicSpreads(8, mapOf(3 to 2f), ComicReaderSettings(pageMode = ComicPageMode.DOUBLE))
        var current = ComicProgress(0, 0)
        val pages = mutableListOf(0)
        while (true) {
            current = current.step(groups, true) ?: break
            pages += current.itemIndex
        }
        assertThat(pages).containsExactly(0, 1, 3, 4, 6).inOrder()
    }

    @Test fun savedPercentagesReturnTheSameSourceAndHalfIncludingTheLastPage() {
        ComicReadingDirection.entries.forEach { direction ->
            listOf(3, 7, 13, 1001).forEach { count ->
                listOf(0, count / 2, count - 1).forEach { index ->
                    listOf(ComicPagePart.LEFT, ComicPagePart.RIGHT).forEach { part ->
                        val saved = ComicProgress(0, index).displayed(ComicPanel(index, part), PageViewport())
                        val restored =
                            comicFractionPosition(0, count, saved.sourceFraction(count, direction), direction, true)
                        assertThat(restored.itemIndex).isEqualTo(index)
                        assertThat(restored.viewport?.comicPart).isEqualTo(part)
                    }
                }
            }
        }
    }

    @Test fun fittingACompletePageKeepsItsHalfButMovingToAnotherPageClearsIt() {
        val saved = ComicProgress(0, 1).displayed(ComicPanel(1, ComicPagePart.RIGHT), PageViewport())
        assertThat(saved.displayed(ComicPanel(1), PageViewport()).viewport?.comicPart).isEqualTo(ComicPagePart.RIGHT)
        assertThat(saved.displayed(ComicPanel(2), PageViewport()).viewport?.comicPart).isNull()
        assertThat(saved.displayed(ComicPanel(1), PageViewport(), wideSource = false).viewport?.comicPart).isNull()
    }

    @Test fun pageLabelsUseOriginalPageNumbersAndTheVisibleHalfOrRange() {
        val progress = ComicProgress(0, 4)
        assertThat(ComicPageDisplay(progress, listOf(4), 20, 4, 20, ComicPagePart.RIGHT).pageLabel)
            .isEqualTo("5/20 页 · 右半")
        assertThat(ComicPageDisplay(progress, listOf(5, 4), 20, 2, 10, ComicPagePart.WHOLE).pageLabel)
            .isEqualTo("5–6/20 页")
    }

    @Test fun croppedContinuousCoordinatesRoundTripToTheOriginalBeforeChangingModes() {
        val mapping = ComicViewportMapping(ComicImageRegion(10, 20, 190, 380), 200, 400)
        val surface = PageViewport(.7f, .8f, 1f)
        val original = mapping.toSource(surface)
        assertThat(original.y).isWithin(.00001f).of(.77f)
        val restored = mapping.toSurface(original)
        assertThat(restored.x).isWithin(.00001f).of(surface.x)
        assertThat(restored.y).isWithin(.00001f).of(surface.y)
    }

    private fun splitSettings(direction: ComicReadingDirection) = ComicReaderSettings(
        direction = direction,
        spreadMode = ComicSpreadMode.SPLIT,
    )

    @Test fun anOutdatedPageNumberClampsToTheLastSourceWithoutKeepingAnUnrelatedHalf() {
        val old = ComicProgress(0, 10, viewport = PageViewport(.75f, comicPart = ComicPagePart.RIGHT))
        val bounded = old.bounded(4)
        assertThat(bounded.itemIndex).isEqualTo(3)
        assertThat(bounded.viewport).isNull()
    }
}
