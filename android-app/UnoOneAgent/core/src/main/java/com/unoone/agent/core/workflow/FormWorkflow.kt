package com.unoone.agent.core.workflow

import java.util.UUID

/**
 * Correlation identifiers for one command request.
 *
 * 2026-12-25 dead-code sweep: the reviewed form-preparation lane (FormRecipe, FrozenFormPlan,
 * WorkflowStatus/Assurance/Report) lost its only consumer when the Secure Browser workflow was
 * removed on 2026-12-20. Archived copies: mission-scripts/removed-2026-12-25.
 */
data class WorkflowCorrelation(val conversationId: String, val requestId: String = UUID.randomUUID().toString()) {
    init { require(conversationId.isNotBlank() && conversationId.length <= 128 && requestId.length in 1..128) }
}
