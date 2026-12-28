package app.vela.core.inspect

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Georgia, National Food Agency: its yearly lists of inspected food businesses, read from the agency's own page and files on the
 * phone (no copy of them is in the app). A row names the operating company, which is the name over the door in about one case of
 * five, so a place is a listed one only when that name agrees AND street and number are the same; every other place shows
 * nothing. The names are Georgian, a map writes them in Georgian or Latin letters and spells both freely ("Kazbegi",
 * "Qazbegi"), so words are compared by their consonants. The page names each year's file, so a new year needs no new build.
 * The rows made from the two newest files are kept for 30 days under [dir]; no place is ever sent.
 */
internal class GeorgiaSource(
    private val http: InspectionHttp,
    private val dir: File?,
    private val clock: () -> Long = System::currentTimeMillis,
) : FoodInspectionSource {
    override val id = "ge-nfa"
    override val slowStart get() = true
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 41.0, 39.9, 43.6, 46.8) && inCountry(lat, lng, "GE")

    internal class Row(val name: String, val town: String, val door: Set<String>, val code: String, val date: String) {
        val words: List<String> get() = name.split(' ')
    }

    @Volatile private var held: List<Row>? = null
    @Volatile private var heldAt = 0L
    private val gate = Mutex()
    /** The read runs on its own: a lookup that stops waiting on a slow line does not throw away what has arrived. */
    private val reader = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var reading: Deferred<List<Row>>? = null

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val doors = doors(address ?: return null)
        if (doors.isEmpty()) return null
        val places = latin(address).split(NO_WORD)
        val here = rows().filter { r -> r.door.any { it in doors } && places.any { it.startsWith(r.town) } }
        InspectionMatcher.lastCandidates = here.size
        val mine = latin(name).split(NO_WORD).filter { it.length > 1 && it !in PLAIN && !it.all(Char::isDigit) }.distinct()
        val best = here.filter { agree(mine, it.words) }.maxByOrNull { it.date } ?: return null
        val all = here.filter { it.name == best.name }.sortedByDescending { it.date }.distinctBy { it.date }
        InspectionMatcher.noteMatch(name, best.name, address, "name and door")
        val entries = all.map { InspectionEntry(it.date, SAID.getValue(it.code), null, null) }
        return InspectionRecord(AUTHORITY, null, entries[0].result, entries[0].result, null, best.date, entries, PAGE, kind = "COUNT")
    }

    private suspend fun rows(): List<Row> {
        val job = gate.withLock {
            held?.takeIf { clock() - heldAt in 0 until KEPT_MS }?.let { return it }
            reading?.takeIf { it.isActive } ?: reader.async { load() }.also { reading = it }
        }
        return job.await()
    }

    private suspend fun load(): List<Row> {
        val file = dir?.let { File(it, "ge_nfa.tsv") }
        val saved = file?.takeIf { it.isFile && clock() - it.lastModified() in 0 until KEPT_MS }?.let { f -> runCatching { parseRows(f.readText()) }.getOrNull() }
        if (!saved.isNullOrEmpty()) {
            heldAt = file.lastModified()
            held = saved
            return saved
        }
        val fresh = download()
        heldAt = clock()
        held = fresh
        if (file != null) {
            try {
                file.parentFile?.mkdirs()
                file.writeText(fresh.joinToString("\n") { listOf(it.name, it.town, it.door.joinToString(" "), it.code, it.date).joinToString("\t") })
            } catch (e: IOException) {
                // not kept: read again next time
            }
        }
        return fresh
    }

    /** The two newest years' files. A failure is thrown, so it is never taken for "not listed". */
    private suspend fun download(): List<Row> {
        val bytes = http as? InspectionBytes ?: throw InspectionFetchException("no binary transport")
        val page = http.get(PAGE) ?: throw InspectionFetchException("no page")
        val files = files(page)
        if (files.isEmpty()) throw InspectionFetchException("no file on the page")
        val rows = files.flatMap { path ->
            val file = bytes.bytes(HOST + path, MAX_FILE) ?: throw InspectionFetchException("no file")
            rows(XlsSheets.read(file))
        }
        if (rows.isEmpty()) throw InspectionFetchException("no rows")
        return rows.distinctBy { listOf(it.name, it.town, it.door, it.code, it.date) }
    }

    companion object {
        const val PAGE = "https://nfa.gov.ge/Ge/StateControl"
        private const val HOST = "https://nfa.gov.ge"
        private const val AUTHORITY = "National Food Agency, Georgia"
        private const val KEPT_MS = 30L * 24 * 3600 * 1000
        private const val MAX_FILE = 8L * 1024 * 1024

        /** The link of a year's inspection list: its caption is "Inspection (year)" in Georgian. */
        private val LINK = Regex("href=\"(/Ge/Files/Download/\\d+)\"[^>]*>\\s*\u10d8\u10dc\u10e1\u10de\u10d4\u10e5\u10e2\u10d8\u10e0\u10d4\u10d1\u10d0\\s*\\((20\\d\\d)\\)")

        /** The paths of the two newest years' files the page offers. */
        fun files(page: String): List<String> = LINK.findAll(page).map { it.groupValues[2].toInt() to it.groupValues[1] }
            .toList().distinctBy { it.first }.sortedByDescending { it.first }.take(2).map { it.second }

        private fun parseRows(text: String): List<Row> = text.lineSequence().map { it.split('\t') }.filter { it.size == 5 }
            .map { f -> Row(f[0], f[1], f[2].split(' ').toSet(), f[3], f[4]) }.toList()

        /** Words of the business column that mark a place to eat or drink. */
        private val EATS = Regex("რესტორ|კაფე|ბარი|სწრაფი კვების|საზოგადოებრივი კვებ|სასტუმროს სასადილო|სახაჭაპურე|სახინკლე|სასადილო|პიცერ|ყავა|საცხობ|საკონდიტრო|ფუნთუშ")
        private val LAST_BRACKET = Regex("\\(([^()]*(?:\\([^()]*\\))?[^()]*)\\)\\s*$")
        private val QUOTED = Regex("[„\"“”'‘’,]{1,2}\\s*([^„\"“”'‘’,()]{3,})\\s*[„\"“”'‘’]{1,2}")
        private val BRACKET = Regex("\\(\\s*([^()]{3,})\\)")
        private val COMPANY = Regex("^\\s*(შპს|სს|ი/მ|ი\\.მ\\.?|ფ/პ)(?![\\p{L}])[\\s,.„\"“”'‘’]*")
        private val DATE = Regex("(\\d\\d)\\.(\\d\\d)\\.(\\d{4}).*")

        /** The rows of the sheets of one year's file: places to eat or drink that carry a result, a town and a street number. */
        fun rows(sheets: List<XlsSheets.Sheet>): List<Row> = sheets.flatMap { sheet ->
            val head = sheet.rows.firstOrNull()?.map { it.trim() } ?: return@flatMap emptyList<Row>()
            fun column(test: (String) -> Boolean) = head.indexOfFirst(test)
            val region = column { it == "რეგიონი" }
            val date = column { it == "თარიღი" }
            val operator = column { "ბიზნესოპერატორი" in it }
            val address = column { "ფაქტობრივი" in it }
            val activity = column { it == "საქმიანობა" }
            val minor = column { it.startsWith("არაკრიტ") }
            val critical = column { it.startsWith("კრიტიკ") }
            if (listOf(region, date, operator, address, critical).any { it < 0 }) return@flatMap emptyList<Row>()
            sheet.rows.drop(1).mapNotNull { r ->
                fun cell(i: Int) = r.getOrNull(i).orEmpty()
                val who = cell(operator).replace(SPACES, " ").trim()
                val kind = cell(activity).ifEmpty { LAST_BRACKET.find(who)?.groupValues?.get(1) ?: who.takeIf { EATS.containsMatchIn(it) }.orEmpty() }
                if (!EATS.containsMatchIn("$kind $who") || "თონე" in kind) return@mapNotNull null
                val code = when {
                    cell(critical).trim().let { it.isNotEmpty() && it != "არა" && it != "0" } -> "C"
                    cell(minor).trim() == "კი" -> "N"
                    cell(minor).trim().let { it == "არა" || it == "0" || it == "-" } -> "O"
                    else -> return@mapNotNull null
                }
                val words = nameWords(who)
                if (words.isEmpty()) return@mapNotNull null
                val at = cell(address).replace(SPACES, " ")
                val town = TOWNS.firstOrNull { (ka, _) -> Regex("(?:^|[\\s,.])$ka").containsMatchIn(at) }?.second
                    ?: "tbilisi".takeIf { cell(region).trim() == "თბილისი" } ?: return@mapNotNull null
                val door = doors(at.replace(';', ','))
                if (door.isEmpty()) return@mapNotNull null
                val day = DATE.matchEntire(cell(date).trim())?.let { "${it.groupValues[3]}-${it.groupValues[2]}-${it.groupValues[1]}" }.orEmpty()
                Row(words.joinToString(" "), town, door, code, day)
            }
        }

        /** The trading name of a company cell: the quoted name of a restaurant in brackets, else the name after the legal form. */
        internal fun nameWords(cell: String): List<String> {
            val named = cell.contains('(') || "რესტორან" in cell || "კაფე" in cell
            val quoted = if (named) QUOTED.findAll(cell).lastOrNull()?.groupValues?.get(1) else null
            var t = quoted ?: LAST_BRACKET.replace(cell, "").replace(COMPANY, "")
            if (quoted == null) BRACKET.find(t)?.let { t = it.groupValues[1] }
            return latin(t).replace("'", "").replace("\u2019", "").split(NO_WORD)
                .filter { it.length > 1 && it !in PLAIN && !it.all(Char::isDigit) && it !in ROMAN }
        }

        private val ROMAN = setOf("ii", "iii", "iv")
        private val SPACES = Regex("\\s+")
        private val TOWNS = listOf(
            "თბილის" to "tbilisi", "ბათუმ" to "batumi", "ქუთაის" to "kutaisi", "ზუგდიდ" to "zugdidi", "თელავ" to "telavi", "მესტი" to "mestia",
            "გორი" to "gori", "ბორჯომ" to "borjomi", "ბაკურიან" to "bakuriani", "ქობულეთ" to "kobuleti", "რუსთავ" to "rustavi", "ფოთ" to "poti",
            "ოზურგეთ" to "ozurgeti", "სიღნაღ" to "sighnaghi", "მცხეთა" to "mtskheta", "ახალციხ" to "akhaltsikhe", "გუდაურ" to "gudauri",
            "სტეფანწმინდ" to "stepantsminda", "ყვარელ" to "kvareli", "ზესტაფონ" to "zestaponi", "ურეკ" to "ureki", "ხაშურ" to "khashuri",
            "სენაკ" to "senaki", "მარნეულ" to "marneuli", "ქარელ" to "kareli", "დუშეთ" to "dusheti", "ლაგოდეხ" to "lagodekhi",
            "გურჯაან" to "gurjaani", "ამბროლაურ" to "ambrolauri", "წყალტუბ" to "tskaltubo",
        )

        private val SAID = mapOf("C" to "Inspected: critical faults found", "N" to "Inspected: minor faults found", "O" to "Inspected: no faults found")
        private val NO_WORD = Regex("[^a-z0-9]+")
        private val PIECE = Regex("[a-z]+|\\d+")
        private const val LETTERS = "აბგდევზთიკლმნოპჟრსტუფქღყშჩცძწჭხჯჰ"
        private val SOUNDS = "a b g d e v z t i k l m n o p zh r s t u p k gh q sh ch ts dz ts ch kh j h".split(' ')

        /** Words of a name that are no name: kinds of company and house, and the towns. */
        private val PLAIN = ("kape kapes sh kk shps ss im fp restorani restaurant kafe kapebari cafe bari bar pub sasadilo sastumro sastumros hotel hoteli jgupi jgupis group " +
            "kompania company georgia jorjia sakartvelo tbilisi batumi kutaisi mtskheta samzareulo kvebis obiekti sakhachapure sakhinkle pitseria pizza burger the " +
            "and ltd llc house sakhli food pud pudi puds kaperestorani").split(' ').toSet()
        private val NO_STREET = ("kucha kuchis kuchaze kuch gamziri gamziris gamz gamzirze gzatketsili gzatketsilis gzatk nomeri kalaki kalak kalakis tbilisi tbilisis batumi batumis " +
            "kutaisi kutaisis sakartvelo sakartvelos raioni raionis rajoni mikroraioni kvartali korpusi bina sadarbazo sartuli shesakhvevi shesakhvevis dasakhleba " +
            "daba sopeli municipaliteti moedani chikhi mimdebared mimdebare teritoria vakis saburtalos gldanis nadzaladevis didubis chughuretis isnis samgoris " +
            "krtsanisis mtatsmindis dzveli avenue street road lane qucha quchis quchaze qalaqi qalaq").split(' ').toSet()

        internal fun latin(s: String): String =
            InspectionMatcher.fold(s).map { c -> LETTERS.indexOf(c).let { if (it >= 0) SOUNDS[it] else c.toString() } }.joinToString("")

        private val SAME = listOf("gh" to "g", "kh" to "k", "ts" to "c", "dz" to "z", "ck" to "k", "ph" to "p", "sh" to "s", "ch" to "c", "zh" to "j", "th" to "t", "q" to "k", "x" to "ks", "w" to "v", "f" to "p")
        private val VOWEL = Regex("[aeiouyh]")
        private val TWICE = Regex("(.)\\1+")
        private val ENDING = Regex("(is|s|i)$")
        internal fun bones(w: String) = SAME.fold(w) { s, (a, b) -> s.replace(a, b) }.replace(VOWEL, "").replace(TWICE, "$1")

        private fun street(w: String) = bones(w.replace(ENDING, "")).let { if (it.length >= 2) it.take(6) else w.replace('q', 'k').take(4) }

        /** "78 Zurab Gorgiladze St" and the Georgian way round: every street word of one comma part with every number in it. */
        internal fun doors(address: String): Set<String> = address.split(',').flatMap { part ->
            val t = PIECE.findAll(latin(part.replace("\u2116", " ").replace('#', ' '))).map { it.value }.toList()
            val numbers = t.filter { it[0].isDigit() && it.length <= 3 }.map { it.trimStart('0') }
            t.filter { it[0].isLetter() && it.length >= 4 && it !in NO_STREET }.flatMap { w -> numbers.map { "${street(w)}:$it" } }
        }.toSet()

        private fun sameWord(a: String, b: String): Boolean {
            if (a == b) return a.length >= 4
            val x = bones(a)
            return (x.length >= 3 && x == bones(b)) || (a.length >= 5 && a.replace(ENDING, "") == b.replace(ENDING, ""))
        }

        /** Every word of the shorter name stands in the longer one. */
        internal fun agree(a: List<String>, b: List<String>): Boolean {
            if (a.isEmpty() || b.isEmpty()) return false
            val (few, many) = if (a.size <= b.size) a to b else b to a
            return few.all { x -> many.any { sameWord(x, it) } }
        }
    }
}
