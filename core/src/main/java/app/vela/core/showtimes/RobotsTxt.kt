package app.vela.core.showtimes

/** Whether a robots.txt lets [agent] ask for a path: its own group, else `*`; the longest matching rule wins, Allow on a tie. Pure. */
object RobotsTxt {
    private class Rule(val allow: Boolean, val pattern: String)

    fun allows(robots: String, agent: String, path: String): Boolean {
        val groups = HashMap<String, MutableList<Rule>>()
        var names = ArrayList<String>()
        var inRules = false
        for (line in robots.lineSequence()) {
            val text = line.substringBefore('#').trim()
            val key = text.substringBefore(':').trim().lowercase()
            val value = text.substringAfter(':', "").trim()
            when (key) {
                "user-agent" -> {
                    if (inRules) { names = ArrayList(); inRules = false }
                    names.add(value.lowercase())
                    groups.getOrPut(value.lowercase()) { ArrayList() }
                }
                "allow", "disallow" -> {
                    inRules = true
                    if (value.isNotEmpty()) names.forEach { groups.getValue(it).add(Rule(key == "allow", value)) }
                }
            }
        }
        val rules = groups[agent.lowercase()] ?: groups["*"] ?: return true
        return rules.filter { matches(it.pattern, path) }
            .maxWithOrNull(compareBy<Rule>({ it.pattern.length }, { it.allow }))?.allow ?: true
    }

    private fun matches(pattern: String, path: String): Boolean {
        val anchored = pattern.endsWith("$")
        val body = pattern.removeSuffix("$").split('*').joinToString(".*") { Regex.escape(it) }
        return Regex("^$body" + if (anchored) "$" else ".*", RegexOption.DOT_MATCHES_ALL).matches(path)
    }
}
