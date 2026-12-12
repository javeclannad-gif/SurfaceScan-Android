package com.surfacescan

import kotlin.math.max
import kotlin.math.min

/**
 * Keeps independent evidence visible and marks overlapping AI/classical candidates as
 * corroborated. Agreement is not proof; disagreement is retained rather than discarded.
 */
internal object EvidenceFusionEngine {
    fun fuse(model: List<Box>, classical: List<Box>): List<Box> {
        val remainingClassical = classical.toMutableList()
        val output = ArrayList<Box>(model.size + classical.size)
        for (ai in model) {
            val matchIndex = remainingClassical.indices
                .filter { remainingClassical[it].cls == ai.cls }
                .maxByOrNull { iou(ai, remainingClassical[it]) }
            if (matchIndex != null && iou(ai, remainingClassical[matchIndex]) >= 0.20f) {
                remainingClassical.removeAt(matchIndex)
                output += ai.copy(source = CandidateSource.FUSED)
            } else {
                output += ai
            }
        }
        output += remainingClassical
        return output.sortedByDescending { if (it.source == CandidateSource.FUSED) 2 else 1 }
            .take(30)
    }

    private fun iou(a: Box, b: Box): Float {
        val w = max(0f, min(a.x2, b.x2) - max(a.x1, b.x1))
        val h = max(0f, min(a.y2, b.y2) - max(a.y1, b.y1))
        val intersection = w * h
        val union = (a.x2 - a.x1) * (a.y2 - a.y1) +
            (b.x2 - b.x1) * (b.y2 - b.y1) - intersection
        return if (union <= 0f) 0f else intersection / union
    }
}
