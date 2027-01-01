package app.vela.core.airport

import app.vela.core.util.scan
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonPrimitive

private val HTML_JSON = Json { isLenient = true; ignoreUnknownKeys = true }

private fun JsonElement?.htmlObj(): JsonObject? = this as? JsonObject
private fun JsonElement?.htmlArr(): JsonArray? = this as? JsonArray
private fun JsonElement?.htmlStr(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private fun htmlClean(s: String): String {
    var t = s.replace(Regex("""<[^>]*>"""), " ")
    t = t.replace('\u00A0', ' ')
    t = t.replace("&nbsp;", " ").replace("&amp;", "&")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&#8211;", "\u2013").replace("&#8212;", "\u2014")
        .replace("&ndash;", "\u2013").replace("&mdash;", "\u2014")
        .replace("&#39;", "'").replace("&#x27;", "'")
    return t.replace(Regex("""\s+"""), " ").trim()
}

/** SFO: server table `flysfo-checkpoints-table`, one row per checkpoint, General + PreCheck columns. */
internal object SfoParser {
    private val TABLE = Regex(
        """<table\b[^>]*\bclass\s*=\s*["'][^"']*flysfo-checkpoints-table[^"']*["'][^>]*>(.*?)</table>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val ROW = Regex("""<tr\b[^>]*>(.*?)</tr>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val CELL = Regex("""<td\b[^>]*>(.*?)</td>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val MINS = Regex("""(?<![\d-])(\d+)\s*mins?""", RegexOption.IGNORE_CASE)

    fun parse(body: String): List<Checkpoint> {
        if (body.isBlank()) return emptyList()
        val table = TABLE.find(body)?.groupValues?.get(1) ?: return emptyList()
        val out = ArrayList<Checkpoint>()
        for (row in ROW.scan(table)) {
            val cells = CELL.findAll(row.groupValues[1]).map { htmlClean(it.groupValues[1]) }.toList()
            if (cells.size < 3) continue
            val name = cells[0].trim()
            if (name.isEmpty()) continue
            lane(name, cells[1], CheckpointKind.SECURITY, null)?.let { out += it }
            lane("$name PreCheck", cells[2], CheckpointKind.SECURITY_PRECHECK, name)?.let { out += it }
        }
        return out
    }

    private fun lane(name: String, text: String, kind: CheckpointKind, serves: String?): Checkpoint? {
        val t = text.trim()
        if (t.isEmpty()) return null
        if ("closed" in t.lowercase()) return Checkpoint(name, serves, kind, status = CheckpointStatus.CLOSED)
        val m = MINS.find(t)
        return if (m != null) {
            val v = m.groupValues[1].toIntOrNull()?.takeIf { it in 0..(24 * 60) } ?: return null
            Checkpoint(name, serves, kind, v, v, CheckpointStatus.OPEN)
        } else {
            Checkpoint(name, serves, kind, status = CheckpointStatus.UNKNOWN)
        }
    }
}

/** JAX: home-page `checkpoint-container`, three lanes with a `bold` figure span. */
internal object JaxParser {
    private val LANE = Regex(
        """<div\b[^>]*\bclass\s*=\s*["'][^"']*\blabel\b[^"']*["'][^>]*>(.*?)</div>\s*""" +
            """<div\b[^>]*\bclass\s*=\s*["'][^"']*\btime\b[^"']*["'][^>]*>(.*?)</div>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val BOLD = Regex(
        """<span\b[^>]*\bclass\s*=\s*["'][^"']*\bbold\b[^"']*["'][^>]*>(.*?)</span>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val MINS = Regex("""(?<![\d-])(\d+)\s*mins?""", RegexOption.IGNORE_CASE)

    fun parse(body: String): List<Checkpoint> {
        if (body.isBlank() || !body.contains("checkpoint-container")) return emptyList()
        val out = ArrayList<Checkpoint>()
        for (m in LANE.scan(body)) {
            val label = htmlClean(m.groupValues[1]).lowercase()
            val timeInner = m.groupValues[2]
            val figure = BOLD.find(timeInner)?.let { htmlClean(it.groupValues[1]) } ?: htmlClean(timeInner)
            val (name, kind) = when {
                "military" in label -> "Military" to CheckpointKind.SECURITY
                "tsa" in label && "pre" in label -> "TSA PreCheck" to CheckpointKind.SECURITY_PRECHECK
                "standard" in label -> "Standard" to CheckpointKind.SECURITY
                else -> continue
            }
            out += lane(name, figure, kind)
        }
        return out
    }

    private fun lane(name: String, figure: String, kind: CheckpointKind): Checkpoint {
        val t = figure.trim()
        val low = t.lowercase()
        if ("closed" in low) return Checkpoint(name, null, kind, status = CheckpointStatus.CLOSED)
        if (low == "no wait" || low == "no waits" || low == "no waiting") {
            return Checkpoint(name, null, kind, 0, 0, CheckpointStatus.OPEN)
        }
        val v = MINS.find(t)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..(24 * 60) }
        return if (v != null) Checkpoint(name, null, kind, v, v, CheckpointStatus.OPEN)
        else Checkpoint(name, null, kind, status = CheckpointStatus.UNKNOWN)
    }
}

/** OMA: `tsa-wait-times-element` list, one range per concourse. */
internal object OmaParser {
    private val LI = Regex(
        """<li\b[^>]*\bclass\s*=\s*["'][^"']*tsa-wait-times-element_concourse-list_concourse-info[^"']*["'][^>]*>(.*?)</li>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val TITLE = Regex(
        """<span\b[^>]*\bclass\s*=\s*["'][^"']*concourse-list_concourse-info_title[^"']*["'][^>]*>(.*?)</span>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val TIME = Regex(
        """<span\b[^>]*\bclass\s*=\s*["'][^"']*concourse-info_time[^"']*["'][^>]*>(.*?)</span>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val RANGE = Regex("""(?<![\d-])(\d+)\s*[-–\u2014]\s*(\d+)(?!\d)""")
    private val ONE = Regex("""(?<![\d-])(\d+)(?!\d)""")

    fun parse(body: String): List<Checkpoint> {
        if (body.isBlank() || !body.contains("tsa-wait-times-element")) return emptyList()
        val out = ArrayList<Checkpoint>()
        for (li in LI.scan(body)) {
            val inner = li.groupValues[1]
            val title = TITLE.find(inner)?.let { htmlClean(it.groupValues[1]) }?.takeIf { it.isNotEmpty() } ?: continue
            val time = TIME.find(inner)?.let { htmlClean(it.groupValues[1]) } ?: continue
            if (!inner.contains("minute", ignoreCase = true)) continue
            val r = RANGE.find(time)
            val (a, b) = if (r != null) {
                val x = r.groupValues[1].toIntOrNull() ?: continue
                val y = r.groupValues[2].toIntOrNull() ?: continue
                x to y
            } else {
                val v = ONE.find(time)?.groupValues?.get(1)?.toIntOrNull() ?: continue
                v to v
            }
            if (a !in 0..(24 * 60) || b !in 0..(24 * 60)) continue
            out += Checkpoint(title, null, CheckpointKind.SECURITY, minOf(a, b), maxOf(a, b), CheckpointStatus.OPEN)
        }
        return out
    }
}

/** STL: single `role=meter` circle with an aria-label and a "0 – N minutes" caption. Historical estimate, not a sensor. */
internal object StlParser {
    private val METER = Regex(
        """<div\b(?=[^>]*\brole\s*=\s*["']meter["'])(?=[^>]*\bcircle\b)[^>]*>(.*?)</div>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val ARIA = Regex("""\baria-label\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)
    private val RANGE = Regex("""(?<![\d-])(\d+)\s*[–\u2014\-]\s*(\d+)(?!\d)""")
    private val ONE = Regex("""(?<![\d-])(\d+)(?!\d)""")

    fun parse(body: String): List<Checkpoint> {
        if (body.isBlank()) return emptyList()
        val m = METER.scan(body).firstOrNull { it.value.contains("Wait time is approximately", ignoreCase = true) } ?: return emptyList()
        val inner = htmlClean(m.groupValues[1])
        val ariaMatch = ARIA.find(m.value)
        val aria = ariaMatch?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }.orEmpty()
        val r = RANGE.find(inner) ?: RANGE.find(aria)
        val (a, b) = if (r != null) {
            val x = r.groupValues[1].toIntOrNull() ?: return emptyList()
            val y = r.groupValues[2].toIntOrNull() ?: return emptyList()
            x to y
        } else {
            val v = ONE.find(inner)?.groupValues?.get(1)?.toIntOrNull()
                ?: ONE.find(aria)?.groupValues?.get(1)?.toIntOrNull()
                ?: return emptyList()
            v to v
        }
        if (a !in 0..(24 * 60) || b !in 0..(24 * 60)) return emptyList()
        return listOf(
            Checkpoint("Security", null, CheckpointKind.SECURITY, minOf(a, b), maxOf(a, b), CheckpointStatus.OPEN, note = "Estimate"),
        )
    }
}

/** BLQ: home-page `waiting-time` block, "Up to N Min." plus a "Last update HH:MM" stamp. */
internal object BlqParser {
    private val BLOCK = Regex(
        """<div\b[^>]*\bclass\s*=\s*["'][^"']*\bwaiting-time\b[^"']*["'][^>]*>(.*?)</div>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val NUM = Regex("""(?<![\d-])(\d+)\s*min(?:s|utes?)?\b""", RegexOption.IGNORE_CASE)

    fun parse(body: String): List<Checkpoint> {
        if (body.isBlank()) return emptyList()
        if (!body.contains("Waiting time at security", ignoreCase = true)) return emptyList()
        if (!body.contains("Last update", ignoreCase = true)) return emptyList()
        val inner = BLOCK.find(body)?.groupValues?.get(1) ?: return emptyList()
        val text = htmlClean(inner)
        val v = NUM.find(text)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..(24 * 60) } ?: return emptyList()
        val upTo = "up to" in text.lowercase()
        val (a, b) = if (upTo) 0 to v else v to v
        return listOf(Checkpoint("Security", null, CheckpointKind.SECURITY, a, b, CheckpointStatus.OPEN))
    }
}

/**
 * NRT: full page HTML holds the ranges inside the `__NEXT_DATA__` script
 * (`props.pageProps.pfmDetail.securityDetails[]`); the saved fixture is that array
 * trimmed to `{"securityDetails":[...]}`. `congestion.text` is read only through the
 * numeric `N~M分` pattern; out-of-hours rows are CLOSED; names are English
 * "Terminal N [letter]" built from `terminalKey` plus Latin letters/digits in `name`.
 */
internal object NrtParser {
    private val NEXTDATA = Regex(
        """<script\b[^>]*\bid\s*=\s*["']__NEXT_DATA__["'][^>]*>(.*?)</script>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val RANGE = Regex("""(?<![\d-])(\d+)\s*[~\u301C\uFF5E\uFF5E〜～]\s*(\d+)(?!\d)\s*分""")
    private val LATIN = Regex("""[A-Za-z0-9]+""")
    private val TERMINAL = Regex("""T(\d+)""", RegexOption.IGNORE_CASE)

    fun parse(body: String): List<Checkpoint> {
        if (body.isBlank()) return emptyList()
        val jsonText = NEXTDATA.find(body)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() } ?: body.trim()
        if (!jsonText.startsWith("{") && !jsonText.startsWith("[")) return emptyList()
        val root = try {
            HTML_JSON.parseToJsonElement(jsonText)
        } catch (e: Exception) {
            return emptyList()
        }
        val arr = root.htmlObj()?.get("securityDetails")?.htmlArr()
            ?: root.htmlObj()?.get("props")?.htmlObj()?.get("pageProps")?.htmlObj()
                ?.get("pfmDetail")?.htmlObj()?.get("securityDetails")?.htmlArr()
            ?: return emptyList()
        val out = ArrayList<Checkpoint>()
        for (el in arr) {
            val o = el.htmlObj() ?: continue
            val rawName = o["name"]?.htmlStr()?.trim().orEmpty()
            val loc = o["location"]?.htmlObj()
            val terminalKey = loc?.get("terminalKey")?.htmlStr()?.trim().orEmpty()
            val termNum = TERMINAL.find(terminalKey)?.groupValues?.get(1)
                ?: TERMINAL.find(rawName)?.groupValues?.get(1)
                ?: continue
            val terminalLabel = "Terminal $termNum"
            val stripped = rawName.replace(
                Regex("""(?:第\s*$termNum\s*ターミナル|Terminal\s*$termNum|T$termNum)""", RegexOption.IGNORE_CASE), " ",
            )
            val suffix = LATIN.findAll(stripped).map { it.value }
                .filter { it.uppercase() != terminalKey.uppercase() && it.uppercase() != "T$termNum" }
                .joinToString(" ").trim()
            val name = if (suffix.isEmpty()) terminalLabel else "$terminalLabel $suffix"
            if (name.isEmpty()) continue
            val text = o["congestion"]?.htmlObj()?.get("text")?.htmlStr()?.trim().orEmpty()
            val r = RANGE.find(text)
            if (r != null) {
                val a = r.groupValues[1].toIntOrNull() ?: continue
                val b = r.groupValues[2].toIntOrNull() ?: continue
                if (a !in 0..(24 * 60) || b !in 0..(24 * 60)) continue
                out += Checkpoint(name, terminalLabel, CheckpointKind.SECURITY, minOf(a, b), maxOf(a, b), CheckpointStatus.OPEN)
            } else if ("時間外" in text) {
                out += Checkpoint(name, terminalLabel, CheckpointKind.SECURITY, status = CheckpointStatus.CLOSED)
            } else {
                out += Checkpoint(name, terminalLabel, CheckpointKind.SECURITY, status = CheckpointStatus.UNKNOWN)
            }
        }
        return out
    }
}

/** BNA: homepage TSA Wait Times card (`<h3><span>TSA</span> Wait Times</h3>...<h4>...</h4>`). */
internal object BnaParser {
    private val CARD = Regex(
        """<h3\b[^>]*>\s*<span\b[^>]*>\s*TSA\s*</span>\s*Wait\s+Times\s*</h3>[\s\S]{0,600}?<h4\b[^>]*>(.*?)</h4>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )

    fun parse(body: String): List<Checkpoint> {
        if (body.isBlank()) return emptyList()
        val raw = CARD.find(body)?.groupValues?.get(1)?.let(::htmlClean)?.takeIf { it.isNotEmpty() } ?: return emptyList()
        val w = WaitText.parse(raw) ?: return emptyList()
        val st = if (w.closed) CheckpointStatus.CLOSED else CheckpointStatus.OPEN
        return listOf(Checkpoint("Main Security", null, CheckpointKind.SECURITY, w.min, w.max, st))
    }
}

/** BWI: homepage `hud_security_table_row_*` table rows with General, Priority and TSA PreCheck columns (CLEAR skipped). */
internal object BwiParser {
    private val ROW = Regex(
        """<tr\b[^>]*class\s*=\s*["'][^"']*hud_security_table_row_[^"']*["'][^>]*>([\s\S]*?)</tr>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val LABEL = Regex(
        """<span\b[^>]*class\s*=\s*["'][^"']*hud_security_hint[^"']*["'][^>]*>[^<]*</span>\s*([^<]+)""",
        RegexOption.IGNORE_CASE,
    )
    private val GEN = Regex("""<td\b[^>]*class\s*=\s*["'][^"']*js-security-[^"']*-general[^"']*["'][^>]*>(.*?)</td>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val PRIO = Regex("""<td\b[^>]*class\s*=\s*["'][^"']*js-security-[^"']*-priority[^"']*["'][^>]*>(.*?)</td>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val PRE = Regex("""<td\b[^>]*class\s*=\s*["'][^"']*js-security-[^"']*-tsa_pre[^"']*["'][^>]*>(.*?)</td>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

    fun parse(body: String): List<Checkpoint> {
        if (body.isBlank() || !body.contains("hud_security_table_row_")) return emptyList()
        val out = ArrayList<Checkpoint>()
        for (row in ROW.scan(body)) {
            val inner = row.groupValues[1]
            val cpCode = LABEL.find(inner)?.groupValues?.get(1)?.let(::htmlClean)?.trim('*', ' ')?.takeIf { it.isNotEmpty() } ?: continue
            val base = "Checkpoint $cpCode"
            fun add(regex: Regex, suffix: String, kind: CheckpointKind) {
                val raw = regex.find(inner)?.groupValues?.get(1)?.let(::htmlClean)?.takeIf { it.isNotEmpty() } ?: return
                val name = if (suffix.isEmpty()) base else "$base $suffix"
                val w = WaitText.parse(raw)
                val st = when {
                    w == null -> CheckpointStatus.UNKNOWN
                    w.closed -> CheckpointStatus.CLOSED
                    else -> CheckpointStatus.OPEN
                }
                out += Checkpoint(name, base, kind, w?.min, w?.max, st)
            }
            add(GEN, "", CheckpointKind.SECURITY)
            add(PRIO, "Priority", CheckpointKind.SECURITY)
            add(PRE, "PreCheck", CheckpointKind.SECURITY_PRECHECK)
        }
        return out
    }
}

/** MSP: `security-wait-time` cards with checkpoint name, lane message and wait text. */
internal object MspParser {
    private val CARD = Regex(
        """<div\b[^>]*class\s*=\s*["'][^"']*security-wait-time__checkpoint-name[^"']*["'][^>]*>\s*<div>(.*?)</div>\s*</div>""" +
            """[\s\S]*?<div\b[^>]*class\s*=\s*["'][^"']*security-wait-time__message[^"']*["'][^>]*>([\s\S]*?)</div>""" +
            """\s*<div\b[^>]*class\s*=\s*["'][^"']*security-wait-time__time[^"']*["'][^>]*>(.*?)</div>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )

    fun parse(body: String): List<Checkpoint> {
        if (body.isBlank() || !body.contains("security-wait-time__checkpoint-name")) return emptyList()
        val out = ArrayList<Checkpoint>()
        for (m in CARD.scan(body)) {
            val name = htmlClean(m.groupValues[1]).takeIf { it.isNotEmpty() } ?: continue
            val msg = htmlClean(m.groupValues[2])
            val waitText = htmlClean(m.groupValues[3])
            val kind = if (msg.contains("precheck", ignoreCase = true)) CheckpointKind.SECURITY_PRECHECK else CheckpointKind.SECURITY
            val serves = when {
                name.startsWith("T1", ignoreCase = true) -> "Terminal 1"
                name.startsWith("T2", ignoreCase = true) -> "Terminal 2"
                else -> null
            }
            val w = WaitText.parse(waitText)
            val st = when {
                w == null -> CheckpointStatus.UNKNOWN
                w.closed -> CheckpointStatus.CLOSED
                else -> CheckpointStatus.OPEN
            }
            out += Checkpoint(name, serves, kind, w?.min, w?.max, st)
        }
        return out
    }
}

/** MHT: homepage `mht_wait_times_standard_waittime1` and `mht_wait_times_tsa_precheck_waittime1` spans. */
internal object MhtParser {
    private val STD = Regex("""id\s*=\s*["']mht_wait_times_standard_waittime\d*["'][^>]*>(.*?)</span>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val PRE = Regex("""id\s*=\s*["']mht_wait_times_tsa_precheck_waittime\d*["'][^>]*>(.*?)</span>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

    fun parse(body: String): List<Checkpoint> {
        if (body.isBlank() || !body.contains("mht_wait_times_")) return emptyList()
        val out = ArrayList<Checkpoint>()
        fun add(regex: Regex, name: String, kind: CheckpointKind) {
            val raw = regex.find(body)?.groupValues?.get(1)?.let(::htmlClean)?.takeIf { it.isNotEmpty() } ?: return
            val w = WaitText.parse(raw) ?: return
            val st = if (w.closed) CheckpointStatus.CLOSED else CheckpointStatus.OPEN
            out += Checkpoint(name, null, kind, w.min, w.max, st)
        }
        add(STD, "Standard", CheckpointKind.SECURITY)
        add(PRE, "TSA PreCheck", CheckpointKind.SECURITY_PRECHECK)
        return out
    }
}

/** CMH: security page average estimate ("3 minutes and 12 seconds"). Rounded up to whole minutes and tagged Estimate. */
internal object CmhParser {
    private val LINE = Regex(
        """anticipate waiting on average for:\s*(?:<br\s*/?>\s*)?(?:<strong[^>]*>)?([^<]+)(?:</strong>)?""",
        RegexOption.IGNORE_CASE,
    )
    private val MIN = Regex("""(?<![\d-])(\d+)\s*minutes?""", RegexOption.IGNORE_CASE)
    private val SEC = Regex("""(?<![\d-])(\d+)\s*seconds?""", RegexOption.IGNORE_CASE)

    fun parse(body: String): List<Checkpoint> {
        if (body.isBlank()) return emptyList()
        val raw = LINE.find(body)?.groupValues?.get(1)?.let(::htmlClean)?.takeIf { it.isNotEmpty() } ?: return emptyList()
        val mins = MIN.find(raw)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..(24 * 60) } ?: 0
        val secs = SEC.find(raw)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..3600 } ?: 0
        if (MIN.find(raw) == null && SEC.find(raw) == null) return emptyList()
        val total = mins + if (secs > 0) (secs + 59) / 60 else 0
        if (total !in 0..(24 * 60)) return emptyList()
        return listOf(Checkpoint("Security", null, CheckpointKind.SECURITY, total, total, CheckpointStatus.OPEN, note = "Estimate"))
    }
}

/** CGN (Cologne Bonn): flight page `Wartezeit vor der Sicherheitskontrolle` minute range ("0-3 Minuten"). */
internal object CgnParser {
    private val BLOCK = Regex(
        """Wartezeit\s+vor\s+der\s+Sicherheitskontrolle\s*:([\s\S]{0,300}?)Minuten""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )

    fun parse(body: String): List<Checkpoint> {
        if (body.isBlank()) return emptyList()
        val inner = BLOCK.find(body)?.groupValues?.get(1)?.let(::htmlClean)?.takeIf { it.isNotEmpty() } ?: return emptyList()
        val w = WaitText.parse(inner) ?: return emptyList()
        val st = if (w.closed) CheckpointStatus.CLOSED else CheckpointStatus.OPEN
        return listOf(Checkpoint("Security", null, CheckpointKind.SECURITY, w.min, w.max, st))
    }
}

/**
 * BUD (Budapest): embedded `waitingTime` JSON in the security-screening HTML page (`instance_data.items[]`
 * with `label` "Terminal 2A"/"Terminal 2B" and `metrics[]` "Normal"/"Fast Track").
 */
internal object BudParser {
    private val ANCHOR = Regex("""waitingTime(?:&quot;|")\s*,\s*(?:&quot;|")page_filter(?:&quot;|")[\s\S]{0,4000}?(?:&quot;|")instance_data(?:&quot;|")\s*:\s*\{""")

    fun parse(body: String): List<Checkpoint> {
        if (body.isBlank()) return emptyList()
        val m = ANCHOR.find(body) ?: return emptyList()
        val unescaped = body.substring(m.range.last).take(4000)
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("\\/", "/")
        val objJson = extractBalancedObject(unescaped) ?: return emptyList()
        val root = try {
            HTML_JSON.parseToJsonElement(objJson).htmlObj()
        } catch (_: Exception) {
            null
        } ?: return emptyList()
        val items = root["items"]?.htmlArr() ?: return emptyList()
        val out = ArrayList<Checkpoint>()
        for (el in items) {
            val item = el.htmlObj() ?: continue
            val term = item["label"]?.htmlStr()?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val metrics = item["metrics"]?.htmlArr() ?: continue
            for (mEl in metrics) {
                val mo = mEl.htmlObj() ?: continue
                val lane = mo["label"]?.htmlStr()?.trim().orEmpty()
                val rawMins = mo["minutes"]?.htmlStr()?.trim().orEmpty()
                val name = if (lane.isEmpty()) term else "$term $lane"
                val w = WaitText.parse(rawMins)
                val st = when {
                    w == null -> CheckpointStatus.UNKNOWN
                    w.closed -> CheckpointStatus.CLOSED
                    else -> CheckpointStatus.OPEN
                }
                out += Checkpoint(name, term, CheckpointKind.SECURITY, w?.min, w?.max, st)
            }
        }
        return out
    }

    private fun extractBalancedObject(s: String): String? {
        if (!s.startsWith("{")) return null
        var depth = 0
        var inStr = false
        var esc = false
        for (i in s.indices) {
            val ch = s[i]
            if (inStr) {
                if (esc) esc = false
                else if (ch == '\\') esc = true
                else if (ch == '"') inStr = false
            } else {
                when (ch) {
                    '"' -> inStr = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return s.substring(0, i + 1)
                    }
                }
            }
        }
        return null
    }
}

/** FCO (Rome Fiumicino): `security-checks__timing` blocks ("Terminal 1: <time>1 min</time>"). */
internal object FcoParser {
    private val SECTION = Regex(
        """<div\b[^>]*class\s*=\s*["'][^"']*security-checks__timing[^"']*["'][^>]*>([\s\S]{0,4000}?)<button\b""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val ENTRY = Regex("""(Terminal\s+\d+)\s*:\s*<time\b[^>]*>(.*?)</time>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

    fun parse(body: String): List<Checkpoint> {
        if (body.isBlank() || !body.contains("security-checks__terminal")) return emptyList()
        val scope = SECTION.find(body)?.groupValues?.get(1) ?: body
        val out = ArrayList<Checkpoint>()
        for (m in ENTRY.scan(scope)) {
            val term = htmlClean(m.groupValues[1])
            val raw = htmlClean(m.groupValues[2])
            if (term.isEmpty() || raw.isEmpty()) continue
            val w = WaitText.parse(raw) ?: continue
            val st = if (w.closed) CheckpointStatus.CLOSED else CheckpointStatus.OPEN
            out += Checkpoint(term, term, CheckpointKind.SECURITY, w.min, w.max, st)
        }
        return out
    }
}

/** Plain-GET HTML group: SFO, NRT, JAX, OMA, STL, BLQ, BNA, BWI, MSP, MHT, CMH, CGN, BUD and FCO. One request per airport. */
internal fun registerHtmlAirports(
    map: MutableMap<String, AirportAdapter>,
    fetcher: AirportFetcher,
    clock: () -> Long,
) {
    fun single(iata: String, source: String, url: String, parse: (String) -> List<Checkpoint>) {
        map[iata] = UrlAdapter(source, fetcher, clock, { if (it == iata) url else null }, parse)
    }
    single("SFO", "flysfo.com", "https://www.flysfo.com/passengers/flight-info/security-wait-times", SfoParser::parse)
    single("NRT", "narita-airport.jp", "https://www.narita-airport.jp/ja/airportguide/security/congestion-time/", NrtParser::parse)
    single("JAX", "flyjax.com", "https://www.flyjax.com/", JaxParser::parse)
    single("OMA", "flyoma.com", "https://www.flyoma.com/passenger-services/security-checkpoint-wait-times/", OmaParser::parse)
    single("STL", "flystl.com", "https://www.flystl.com/airport-security/", StlParser::parse)
    single("BLQ", "bologna-airport.it", "https://www.bologna-airport.it/en/", BlqParser::parse)
    single("BNA", "flynashville.com", "https://flynashville.com/", BnaParser::parse)
    single("BWI", "bwiairport.com", "https://bwiairport.com/", BwiParser::parse)
    single("MSP", "mspairport.com", "https://www.mspairport.com/airport/security-screening/security-wait-times", MspParser::parse)
    single("MHT", "flymanchester.com", "https://www.flymanchester.com/", MhtParser::parse)
    single("CMH", "flycolumbus.com", "https://flycolumbus.com/passengers/security/", CmhParser::parse)
    single("CGN", "koeln-bonn-airport.de", "https://www.koeln-bonn-airport.de/fluggaeste/fluege/abflug-ankunft.html", CgnParser::parse)
    single("BUD", "bud.hu", "https://www.bud.hu/en/flight-and-travel-information/travel/security-screening", BudParser::parse)
    single("FCO", "adr.it", "https://www.adr.it/web/aeroporti-di-roma-en", FcoParser::parse)
}
