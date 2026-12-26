package com.grokbookreader.app.playback

import com.grokbookreader.app.capture.PageOverlapDeduper
import com.grokbookreader.app.translation.TextChunker
import com.grokbookreader.app.translation.TrailingSentenceSplitter
import com.grokbookreader.app.translation.UnspeakableBlockDetector

data class CarryOverSession(
    val lastRawCapturedPage: String = "",
    val pendingCarryOverFragment: String = "",
    val pendingUnspeakableBlock: String = "",
    val unspeakableSpanPages: Int = 0,
) {
    fun clear(): CarryOverSession = CarryOverSession()

    fun clearCarryOver(): CarryOverSession = copy(
        pendingCarryOverFragment = "",
        pendingUnspeakableBlock = "",
        unspeakableSpanPages = 0,
    )

    fun prepareManualRead(
        raw: String,
        deferTrailingSentence: Boolean,
        summarizeUnspeakable: Boolean = false,
        deferUnspeakable: Boolean = false,
        autoAdvanceUnspeakable: Boolean = false,
    ): PreparedPage {
        val cleaned = TextChunker.normalize(raw)
        if (!summarizeUnspeakable) {
            return prepareSpeakableManualRead(cleaned, deferTrailingSentence)
        }
        return planPage(
            pageText = cleaned,
            rawCapturedPage = cleaned,
            deferTrailingSentence = deferTrailingSentence,
            deferUnspeakable = deferUnspeakable,
            autoAdvanceUnspeakable = autoAdvanceUnspeakable,
            pendingProse = "",
            pendingBlock = "",
            spanPages = 0,
        )
    }

    fun continuationSource(raw: String): String {
        val cleaned = TextChunker.normalize(raw)
        if (lastRawCapturedPage.isBlank()) return cleaned
        return PageOverlapDeduper.analyze(lastRawCapturedPage, cleaned).text
    }

    fun prepareContinuation(
        raw: String,
        summarizeUnspeakable: Boolean = false,
        deferUnspeakable: Boolean = false,
        autoAdvanceUnspeakable: Boolean = false,
        deferTrailingSentence: Boolean = true,
    ): PreparedPage {
        val cleaned = TextChunker.normalize(raw)
        val identical = lastRawCapturedPage.isNotBlank() &&
            PageOverlapDeduper.analyze(lastRawCapturedPage, cleaned).identical
        if (identical) {
            return flushAtEndOfBook(summarizeUnspeakable)
        }

        val stripped = if (lastRawCapturedPage.isBlank()) {
            cleaned
        } else {
            PageOverlapDeduper.analyze(lastRawCapturedPage, cleaned).text
        }
        if (!summarizeUnspeakable) {
            val combined = TrailingSentenceSplitter.joinCarryOver(pendingCarryOverFragment, stripped)
            val split = TrailingSentenceSplitter.splitIncompleteTrailingSentence(combined)
            return PreparedPage(
                speakText = split.completeText,
                session = CarryOverSession(
                    lastRawCapturedPage = cleaned,
                    pendingCarryOverFragment = split.deferredFragment,
                ),
                endOfBook = false,
                flushCarryOver = false,
            )
        }
        return planPage(
            pageText = stripped,
            rawCapturedPage = cleaned,
            deferTrailingSentence = deferTrailingSentence,
            deferUnspeakable = deferUnspeakable,
            autoAdvanceUnspeakable = autoAdvanceUnspeakable,
            pendingProse = pendingCarryOverFragment,
            pendingBlock = pendingUnspeakableBlock,
            spanPages = unspeakableSpanPages,
        )
    }

    fun flushPendingUnspeakable(): PreparedPage {
        if (pendingUnspeakableBlock.isBlank()) {
            return PreparedPage(
                speakText = "",
                session = this,
                endOfBook = false,
                flushCarryOver = false,
            )
        }
        return PreparedPage(
            speakText = UnspeakableBlockDetector.wrapCompleteBlock(pendingUnspeakableBlock),
            session = copy(pendingUnspeakableBlock = "", unspeakableSpanPages = 0),
            endOfBook = false,
            flushCarryOver = false,
        )
    }

    private fun prepareSpeakableManualRead(cleaned: String, deferTrailingSentence: Boolean): PreparedPage {
        if (!deferTrailingSentence) {
            return PreparedPage(
                speakText = cleaned,
                session = CarryOverSession(lastRawCapturedPage = cleaned),
                endOfBook = false,
                flushCarryOver = false,
            )
        }
        val split = TrailingSentenceSplitter.splitIncompleteTrailingSentence(cleaned)
        return PreparedPage(
            speakText = split.completeText,
            session = CarryOverSession(
                lastRawCapturedPage = cleaned,
                pendingCarryOverFragment = split.deferredFragment,
            ),
            endOfBook = false,
            flushCarryOver = false,
        )
    }

    private fun flushAtEndOfBook(summarizeUnspeakable: Boolean): PreparedPage {
        val prose = pendingCarryOverFragment
        val block = if (summarizeUnspeakable) pendingUnspeakableBlock else ""
        val speak = buildString {
            if (block.isNotBlank()) {
                append(UnspeakableBlockDetector.wrapCompleteBlock(block))
            }
            if (prose.isNotBlank()) {
                if (isNotEmpty()) append("\n\n")
                append(prose)
            }
        }
        return if (speak.isNotBlank()) {
            PreparedPage(
                speakText = speak,
                session = this,
                endOfBook = true,
                flushCarryOver = true,
            )
        } else {
            PreparedPage(
                speakText = "",
                session = this,
                endOfBook = true,
                flushCarryOver = false,
            )
        }
    }

    private fun planPage(
        pageText: String,
        rawCapturedPage: String,
        deferTrailingSentence: Boolean,
        deferUnspeakable: Boolean,
        autoAdvanceUnspeakable: Boolean,
        pendingProse: String,
        pendingBlock: String,
        spanPages: Int,
    ): PreparedPage {
        var working = pageText
        var block = pendingBlock
        var span = spanPages

        if (block.isNotBlank()) {
            val segmentation = UnspeakableBlockDetector.segment(working)
            when {
                segmentation.entirelyUnspeakable || working.isBlank() -> {
                    block = UnspeakableBlockDetector.appendBlock(block, working)
                    span += 1
                    return holdOrFlushBlock(
                        block = block,
                        span = span,
                        rawCapturedPage = rawCapturedPage,
                        deferUnspeakable = deferUnspeakable,
                        autoAdvanceUnspeakable = autoAdvanceUnspeakable,
                    )
                }
                segmentation.startsWithUnspeakable -> {
                    block = UnspeakableBlockDetector.appendBlock(block, segmentation.leadingUnspeakable)
                    working = segmentation.textAfterLeadingUnspeakable()
                    span += 1
                }
                else -> {
                    // Code ended at the previous page boundary.
                }
            }
            val completed = UnspeakableBlockDetector.wrapCompleteBlock(block)
            val rest = planSpeakableRemainder(
                pageText = working,
                rawCapturedPage = rawCapturedPage,
                deferTrailingSentence = deferTrailingSentence,
                deferUnspeakable = deferUnspeakable,
                autoAdvanceUnspeakable = autoAdvanceUnspeakable,
                pendingProse = pendingProse,
            )
            val speak = listOf(completed, rest.speakText).filter { it.isNotBlank() }.joinToString("\n\n")
            return rest.copy(
                speakText = speak,
                session = rest.session.copy(
                    lastRawCapturedPage = rawCapturedPage,
                    pendingUnspeakableBlock = rest.session.pendingUnspeakableBlock,
                    unspeakableSpanPages = rest.session.unspeakableSpanPages,
                ),
            )
        }

        val withProse = if (pendingProse.isBlank()) {
            working
        } else if (UnspeakableBlockDetector.startsWithUnspeakable(working)) {
            "$pendingProse\n\n$working"
        } else {
            TrailingSentenceSplitter.joinCarryOver(pendingProse, working)
        }

        val segmentation = UnspeakableBlockDetector.segment(withProse)
        if (segmentation.entirelyUnspeakable) {
            return holdOrFlushBlock(
                block = withProse,
                span = 1,
                rawCapturedPage = rawCapturedPage,
                deferUnspeakable = deferUnspeakable,
                autoAdvanceUnspeakable = autoAdvanceUnspeakable,
            )
        }
        return planSpeakableRemainder(
            pageText = withProse,
            rawCapturedPage = rawCapturedPage,
            deferTrailingSentence = deferTrailingSentence,
            deferUnspeakable = deferUnspeakable,
            autoAdvanceUnspeakable = autoAdvanceUnspeakable,
            pendingProse = "",
        )
    }

    private fun planSpeakableRemainder(
        pageText: String,
        rawCapturedPage: String,
        deferTrailingSentence: Boolean,
        deferUnspeakable: Boolean,
        autoAdvanceUnspeakable: Boolean,
        pendingProse: String,
    ): PreparedPage {
        val segmentation = UnspeakableBlockDetector.segment(pageText)
        if (deferUnspeakable && segmentation.endsWithUnspeakable) {
            val prose = segmentation.textBeforeTrailingUnspeakable()
            val trailing = segmentation.trailingUnspeakable
            // Speak the prose that precedes a trailing code block now. The page-boundary
            // deferral belongs to the unspeakable block, not to an unfinished prose sentence.
            return PreparedPage(
                speakText = UnspeakableBlockDetector.wrapUnspeakableBlocks(prose),
                session = CarryOverSession(
                    lastRawCapturedPage = rawCapturedPage,
                    pendingCarryOverFragment = "",
                    pendingUnspeakableBlock = trailing,
                    unspeakableSpanPages = 1,
                ),
                endOfBook = false,
                flushCarryOver = false,
                needsMorePages = autoAdvanceUnspeakable && prose.isBlank(),
                waitForNextPage = !autoAdvanceUnspeakable && prose.isBlank(),
            )
        }

        val prosePlan = deferTrailingProseSentence(pageText, deferTrailingSentence)
        return PreparedPage(
            speakText = prosePlan.first,
            session = CarryOverSession(
                lastRawCapturedPage = rawCapturedPage,
                pendingCarryOverFragment = prosePlan.second,
                pendingUnspeakableBlock = "",
                unspeakableSpanPages = 0,
            ),
            endOfBook = false,
            flushCarryOver = false,
        )
    }

    private fun holdOrFlushBlock(
        block: String,
        span: Int,
        rawCapturedPage: String,
        deferUnspeakable: Boolean,
        autoAdvanceUnspeakable: Boolean,
    ): PreparedPage {
        val capped = span >= UnspeakableBlockDetector.MAX_UNSPEAKABLE_SPAN_PAGES
        if (!deferUnspeakable || capped) {
            return PreparedPage(
                speakText = UnspeakableBlockDetector.wrapCompleteBlock(block),
                session = CarryOverSession(lastRawCapturedPage = rawCapturedPage),
                endOfBook = false,
                flushCarryOver = false,
            )
        }
        return PreparedPage(
            speakText = "",
            session = CarryOverSession(
                lastRawCapturedPage = rawCapturedPage,
                pendingUnspeakableBlock = block,
                unspeakableSpanPages = span,
            ),
            endOfBook = false,
            flushCarryOver = false,
            needsMorePages = autoAdvanceUnspeakable,
            waitForNextPage = !autoAdvanceUnspeakable,
        )
    }

    private fun deferTrailingProseSentence(text: String, defer: Boolean): Pair<String, String> {
        val segmentation = UnspeakableBlockDetector.segment(text)
        if (segmentation.segments.isEmpty()) return "" to ""
        if (!defer || segmentation.endsWithUnspeakable) {
            return UnspeakableBlockDetector.wrapUnspeakableBlocks(text) to ""
        }
        val lastIndex = segmentation.segments.indexOfLast { it.text.isNotBlank() }
        val last = segmentation.segments[lastIndex]
        if (last.kind != com.grokbookreader.app.translation.PageSegmentKind.PROSE) {
            return UnspeakableBlockDetector.wrapUnspeakableBlocks(text) to ""
        }
        val split = TrailingSentenceSplitter.splitIncompleteTrailingSentence(last.text)
        val prefix = segmentation.segments.take(lastIndex)
        val spokenLast = split.completeText
        val spokenSegments = if (spokenLast.isBlank()) prefix else prefix + last.copy(text = spokenLast)
        val speak = spokenSegments.joinToString("\n\n") { segment ->
            if (segment.kind == com.grokbookreader.app.translation.PageSegmentKind.UNSPEAKABLE) {
                UnspeakableBlockDetector.wrapCompleteBlock(segment.text)
            } else {
                segment.text
            }
        }.trim()
        return speak to split.deferredFragment
    }
}

data class UnspeakablePlanFlags(
    val summarize: Boolean,
    val deferUnspeakable: Boolean,
    val autoAdvance: Boolean,
    val deferTrailingSentence: Boolean,
)

enum class PageSpeakResult {
    SPOKEN,
    HELD_FOR_MORE_PAGES,
    WAITING_FOR_NEXT_PAGE,
    FAILED,
}

data class PreparedPage(
    val speakText: String,
    val session: CarryOverSession,
    val endOfBook: Boolean,
    val flushCarryOver: Boolean,
    val needsMorePages: Boolean = false,
    val waitForNextPage: Boolean = false,
)
