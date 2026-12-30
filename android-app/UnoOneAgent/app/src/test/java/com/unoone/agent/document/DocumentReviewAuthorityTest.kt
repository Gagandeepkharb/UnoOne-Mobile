package com.unoone.agent.document

import org.junit.Assert.*
import org.junit.Test

class DocumentReviewAuthorityTest {
    private val summary = DocumentSummaryPolicy.Summary("a.txt", "Inert source", false, "Extract")
    @Test fun explicitExactReviewIsSingleUse() {
        val gate = DocumentReviewAuthority({ true }, { 1 })
        val review = gate.issue(summary, DocumentOutputAction.SAVE_NOTE)!!
        assertTrue(gate.consume(review, summary))
        assertFalse(gate.consume(review, summary))
    }
    @Test fun stopThenResumeCannotReviveOldReview() {
        var generation = 1L
        val gate = DocumentReviewAuthority({ true }, { generation })
        val review = gate.issue(summary, DocumentOutputAction.SHARE)!!
        generation++
        assertFalse(gate.consume(review, summary))
    }
    @Test fun disabledOrReplacedSourceRejectsReview() {
        var enabled = true
        val gate = DocumentReviewAuthority({ enabled }, { 1 })
        var review = gate.issue(summary, DocumentOutputAction.SAVE_NOTE)!!
        assertFalse(gate.consume(review, summary.copy(text = "changed")))
        review = gate.issue(summary, DocumentOutputAction.SHARE)!!
        enabled = false
        assertFalse(gate.consume(review, summary))
        assertNull(gate.issue(summary, DocumentOutputAction.SAVE_NOTE))
    }
    @Test fun changedActionForgedReviewAndDismissalDoNotGrantEffect() {
        val gate = DocumentReviewAuthority({ true }, { 1 })
        val review = gate.issue(summary, DocumentOutputAction.SHARE)!!
        assertFalse(gate.consume(review.copy(action = DocumentOutputAction.SAVE_NOTE), summary))
        gate.invalidate()
        assertFalse(gate.consume(review, summary))
    }
}
