package com.trackermaster.core.domain.model

enum class ImpactQuadrant(val label: String) {
    HIGH_LOW("Alto impacto · Bajo esfuerzo"), HIGH_HIGH("Alto impacto · Alto esfuerzo"),
    LOW_LOW("Bajo impacto · Bajo esfuerzo"), LOW_HIGH("Bajo impacto · Alto esfuerzo"),
    UNRATED("Sin datos suficientes")
}

object TaskImpactMatrix {
    const val DEFAULT_EFFORT_MINUTES = 60
    fun quadrant(impact: Int?, minutes: Int?, threshold: Int = DEFAULT_EFFORT_MINUTES): ImpactQuadrant {
        require(threshold in 1..1440)
        if (impact == null || impact !in 1..5 || minutes == null || minutes !in 1..1440) return ImpactQuadrant.UNRATED
        return when {
            impact >= 4 && minutes <= threshold -> ImpactQuadrant.HIGH_LOW
            impact >= 4 -> ImpactQuadrant.HIGH_HIGH
            minutes <= threshold -> ImpactQuadrant.LOW_LOW
            else -> ImpactQuadrant.LOW_HIGH
        }
    }
}
