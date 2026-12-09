package app.chud.core.provider

enum class ThinkingLevel(val label: String) {
    INSTANT("Instant"), LIGHT("Light"), MEDIUM("Medium"), HIGH("High"), EXTRA_HIGH("Extra High"), MAX("Max"), ULTRA("Ultra");

    companion object {
        private val byId = mapOf(
            "zero" to INSTANT, "none" to INSTANT,
            "min" to LIGHT, "low" to LIGHT,
            "standard" to MEDIUM, "medium" to MEDIUM,
            "extended" to HIGH, "high" to HIGH,
            "xhigh" to EXTRA_HIGH,
            "max" to MAX,
            "ultra" to ULTRA,
        )

        fun fromId(id: String): ThinkingLevel? = byId[id]
    }
}
