package app.vela.core.incident

/**
 * The German motorway company's service (Die Autobahn GmbH des Bundes) answers one motorway at a time, so a view needs to know
 * which motorways it meets. The shipped table (`tools/incident/build_autobahn.py`) lists the 0.1 degree cells each passes.
 */
object Autobahn {
    private const val CELL = 0.1
    private const val RESOURCE = "/app/vela/core/incident/autobahn_cells.tsv"

    /** Warnings and closures first, then roadworks. */
    val SERVICES = listOf("warning", "closure", "roadworks")

    /** A view over more motorways than this asks the ones that cross most of it. */
    const val MAX_ROADS = 14

    /** `road<TAB>lat,lng lat,lng ...` per line; `#` lines and malformed cells are skipped. */
    fun parseCells(text: String): Map<String, Set<Long>> = text.lineSequence()
        .filter { it.isNotBlank() && !it.startsWith("#") }
        .mapNotNull { line ->
            val road = line.substringBefore('\t').takeIf { ROAD.matches(it) } ?: return@mapNotNull null
            val cells = line.substringAfter('\t', "").split(' ').mapNotNull { c ->
                val a = c.substringBefore(',').toIntOrNull()
                val b = c.substringAfter(',', "").toIntOrNull()
                if (a == null || b == null) null else key(a, b)
            }.toHashSet()
            if (cells.isEmpty()) null else road to (cells as Set<Long>)
        }.toMap()

    private val ROAD = Regex("A[0-9]{1,3}")

    private fun key(latCell: Int, lngCell: Int): Long = latCell * 10_000L + lngCell

    val cells: Map<String, Set<Long>> by lazy {
        parseCells(runCatching { Autobahn::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull().orEmpty())
    }

    /** The motorways that pass through [view], the one in most of its cells first, at most [MAX_ROADS]. */
    fun roadsFor(view: IncidentBox, table: Map<String, Set<Long>> = cells): List<String> {
        val count = table.mapValues { (_, set) ->
            set.count { k ->
                val latCell = Math.floorDiv(k + 5_000L, 10_000L)
                val lngCell = k - latCell * 10_000L
                view.intersects(IncidentBox(latCell * CELL, lngCell * CELL, (latCell + 1) * CELL, (lngCell + 1) * CELL))
            }
        }
        return count.entries.filter { it.value > 0 }.sortedWith(compareBy({ -it.value }, { it.key.drop(1).toIntOrNull() ?: 0 }))
            .take(MAX_ROADS).map { it.key }
    }

    fun urls(base: String, view: IncidentBox): List<String> =
        roadsFor(view).flatMap { road -> SERVICES.map { "${base.trimEnd('/')}/$road/services/$it" } }
}
