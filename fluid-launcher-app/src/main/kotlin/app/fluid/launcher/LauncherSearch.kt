package app.fluid.launcher

/** Local, deterministic app-name search. No model, network or external index is consulted. */
internal object LauncherSearch {
    fun offersHomeSettings(rawQuery: String): Boolean {
        val terms = normalize(rawQuery).split(' ').filter(String::isNotBlank)
        return terms.any { term -> term in setOf("home", "settings", "launcher") }
    }

    fun rank(apps: List<LauncherApp>, rawQuery: String): List<LauncherApp> {
        val query = normalize(rawQuery)
        if (query.isEmpty()) return apps

        return apps.mapNotNull { app ->
            val name = normalize(app.label)
            val packageName = normalize(app.packageName)
            val score = when {
                name == query -> 0
                name.startsWith(query) -> 1
                name.split(' ').any { it.startsWith(query) } -> 2
                name.contains(query) -> 3
                packageName.contains(query) -> 4
                else -> return@mapNotNull null
            }
            app to score
        }.sortedWith(
            compareBy<Pair<LauncherApp, Int>> { it.second }
                .thenBy { normalize(it.first.label) }
                .thenBy { it.first.packageName }
                .thenBy { it.first.className },
        ).map { it.first }
    }

    private fun normalize(value: String): String =
        value.trim().lowercase().replace(Regex("\\s+"), " ")
}
