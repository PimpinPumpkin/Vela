package app.vela.core.data.transit

import app.vela.core.model.TransitAlert
import app.vela.core.model.TransitExtras
import app.vela.core.model.TransitItinerary
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * The trip page's extras out of a Transitous (MOTIS) plan itinerary, pure and network-free:
 * the fare (`withFares=true`, GTFS Fares v2: `fareTransfers` + each leg's `fareTransferIndex`), the
 * leg alerts (`legs[].alerts`, from the agencies' GTFS-Realtime ServiceAlerts) and the agency's fare
 * page. Of 28 cities asked, 6 had fares (Paris, Portland, San Diego, Boston and the Bay Area among them) and 3 had alerts.
 * Nothing is guessed: a fare the feed cannot price for every leg is no fare.
 */
object TransitExtrasParser {
    private const val MAX_ALERTS = 4

    /** The extras of one plan itinerary [it] (its `legs` are [legs]); null when it carries none. */
    internal fun fromPlan(it: JSONObject, legs: JSONArray, locale: Locale = Locale.getDefault()): TransitExtras? {
        val fare = fareOf(it, locale)
        val alerts = alertsOf(legs)
        val url = agencyUrlOf(legs)
        if (fare == null && alerts.isEmpty()) return null
        return TransitExtras(fare?.first, fare?.second, url, alerts)
    }

    // ---- fares ----

    private class Product(val amount: Double, val currency: String, val media: String?, val cash: Boolean)

    /** The adult single-ride products that cover one effective fare leg: the default rider category (or one
     *  with no category), else one named "Adult"; empty when the feed lists none of those. */
    private fun adultProducts(options: JSONArray?): List<Product> {
        options ?: return emptyList()
        // The live reply nests one level deeper than the schema: leg -> options (adult, youth, ...) -> the
        // same product per way to pay. Everything flattens into one list of products.
        val all = ArrayList<JSONObject>()
        fun flat(a: JSONArray) {
            for (i in 0 until a.length()) {
                a.optJSONObject(i)?.let { all += it }
                a.optJSONArray(i)?.let { flat(it) }
            }
        }
        flat(options)
        fun cat(o: JSONObject) = o.optJSONObject("riderCategory")
        val pick = all.filter { cat(it) == null || cat(it)!!.optBoolean("isDefaultFareCategory", false) }
            .ifEmpty { all.filter { cat(it)?.optString("riderCategoryName", "").equals("Adult", ignoreCase = true) } }
        return pick.mapNotNull { o ->
            if (!o.has("amount")) return@mapNotNull null
            val m = o.optJSONObject("media")
            Product(
                o.optDouble("amount", Double.NaN), o.optString("currency", ""),
                m?.optString("fareMediaName", "")?.takeIf { it.isNotBlank() },
                m == null || m.optString("fareMediaType", "NONE") == "NONE",
            )
        }.filter { !it.amount.isNaN() && it.currency.isNotBlank() }
    }

    /** The cheapest of [products] and the non-cash ways to pay that price. */
    private fun cheapest(products: List<Product>): Pair<Double, List<String>>? {
        val min = products.minOfOrNull { it.amount } ?: return null
        val media = products.filter { it.amount == min && !it.cash }.mapNotNull { it.media }.distinct()
        return min to media
    }

    /** (fare text, "Pay with" media) for the whole itinerary, or null when any fare transfer cannot be priced. */
    internal fun fareOf(it: JSONObject, locale: Locale): Pair<String, String?>? {
        val transfers = it.optJSONArray("fareTransfers") ?: return null
        if (transfers.length() == 0) return null
        var total = 0.0
        var currency: String? = null
        val media = LinkedHashSet<String>()
        for (i in 0 until transfers.length()) {
            val ft = transfers.optJSONObject(i) ?: return null
            val legs = ft.optJSONArray("effectiveFareLegProducts") ?: return null
            val legPrices = (0 until legs.length()).map { k ->
                val pr = adultProducts(legs.optJSONArray(k))
                val c = cheapest(pr) ?: return null
                val cur = pr.first().currency
                if (currency != null && currency != cur) return null // two currencies do not add up
                currency = cur
                media += c.second
                c.first
            }
            val transferProducts = ft.optJSONArray("transferProducts")
            val transfer = if (transferProducts == null || transferProducts.length() == 0) 0.0 else {
                val pr = adultProducts(transferProducts)
                val c = cheapest(pr) ?: return null
                if (currency != null && currency != pr.first().currency) return null
                currency = currency ?: pr.first().currency
                c.first
            }
            total += when (ft.optString("rule", "")) {
                "AB" -> transfer
                "A_AB" -> (legPrices.firstOrNull() ?: return null) + transfer
                else -> legPrices.sum() + transfer // A_AB_B, or no rule: one ticket per effective leg
            }
        }
        val cur = currency ?: return null
        return money(total, cur, locale) to media.take(2).joinToString(", ").ifBlank { null }
    }

    internal fun money(amount: Double, currency: String, locale: Locale): String {
        val nf = NumberFormat.getCurrencyInstance(locale)
        runCatching { nf.currency = Currency.getInstance(currency) }.onFailure { return "%.2f %s".format(Locale.ROOT, amount, currency) }
        if (amount % 1.0 == 0.0) { nf.minimumFractionDigits = 0; nf.maximumFractionDigits = 0 }
        return nf.format(amount)
    }

    private fun agencyUrlOf(legs: JSONArray): String? {
        for (i in 0 until legs.length()) {
            val l = legs.optJSONObject(i) ?: continue
            for (key in listOf("agencyFareUrl", "agencyUrl")) {
                val u = l.optString(key, "").trim()
                if (u.startsWith("http://") || u.startsWith("https://")) return u
            }
        }
        return null
    }

    // ---- alerts ----

    private val TAG = Regex("<[^>]*>")
    private val SPACES = Regex("""[ \t ]+""")
    private val NBSP = Regex("&nbsp;|&#160;")

    internal fun plain(text: String): String =
        text.replace(NBSP, " ").replace(TAG, " ").replace(SPACES, " ").lines().joinToString("\n") { it.trim() }.trim()

    /** True when one of [ranges] (`start`/`end` ISO) overlaps [from]..[to]; an end at or before the start is open-ended. */
    private fun active(ranges: JSONArray?, from: Long, to: Long): Boolean {
        if (ranges == null || ranges.length() == 0) return true
        for (i in 0 until ranges.length()) {
            val r = ranges.optJSONObject(i) ?: continue
            val s = Transitous.parseIso(r.optString("start", "")) ?: Long.MIN_VALUE
            val e = Transitous.parseIso(r.optString("end", "")).let { if (it == null || it <= s) Long.MAX_VALUE else it }
            if (s <= to && e >= from) return true
        }
        return false
    }

    internal fun alertsOf(legs: JSONArray): List<TransitAlert> {
        val out = LinkedHashMap<String, TransitAlert>()
        for (i in 0 until legs.length()) {
            val leg = legs.optJSONObject(i) ?: continue
            val list = leg.optJSONArray("alerts") ?: continue
            val from = Transitous.parseIso(leg.optString("startTime", "")) ?: 0L
            val to = Transitous.parseIso(leg.optString("endTime", "")) ?: from
            for (k in 0 until list.length()) {
                val a = list.optJSONObject(k) ?: continue
                val periods = a.optJSONArray("impactPeriod")?.takeIf { it.length() > 0 } ?: a.optJSONArray("communicationPeriod")
                if (!active(periods, from, to)) continue
                val header = plain(a.optString("headerText", ""))
                val desc = plain(a.optString("descriptionText", ""))
                val title = header.ifBlank { desc.lineSequence().firstOrNull().orEmpty().take(120) }
                if (title.length < 3) continue
                val body = desc.takeIf { it.isNotBlank() && it != title && header.isNotBlank() } ?: desc.takeIf { it.length > title.length + 10 }
                val url = a.optString("url", "").trim().takeIf { it.startsWith("http://") || it.startsWith("https://") }
                out.putIfAbsent(title + "|" + body, TransitAlert(title, body, url))
                if (out.size >= MAX_ALERTS) return out.values.toList()
            }
        }
        return out.values.toList()
    }

    // ---- matching a Google itinerary to a Transitous one ----

    private val CLOCK = Regex("""(?<!\d)(\d{1,2}):(\d{2})(?!\d)(?:[\s  ]*([AaPp])(?:\.?[Mm]\.?|(?!\p{L})))?""")

    private fun minutes(text: String?): Int? {
        val m = CLOCK.find(text ?: return null) ?: return null
        var h = m.groupValues[1].toInt()
        val min = m.groupValues[2].toInt()
        when (m.groupValues[3].lowercase()) {
            "p" -> if (h < 12) h += 12
            "a" -> if (h == 12) h = 0
        }
        return if (min > 59 || h > 23) null else h * 60 + min
    }

    /** The plan itinerary among [plans] that is the same journey as [t]: the same lines in the same order and
     *  the first ride boarding within 2 minutes of [t]'s own first boarding clock. Null when none is. */
    fun match(plans: List<TransitItinerary>, t: TransitItinerary): TransitItinerary? {
        fun rides(x: TransitItinerary) = x.steps.filter { it.line != null }
        val want = rides(t)
        if (want.isEmpty()) return null
        fun key(s: app.vela.core.model.TransitStep) = s.line!!.name.trim().lowercase()
        fun board(s: app.vela.core.model.TransitStep) = minutes(s.boardStop?.timeText ?: s.departText)
        val at = board(want[0]) ?: return null
        fun gap(a: Int, b: Int): Int { val d = Math.abs(a - b); return minOf(d, 1440 - d) }
        return plans.mapNotNull { p ->
            val r = rides(p)
            if (r.size != want.size || r.indices.any { key(r[it]) != key(want[it]) }) return@mapNotNull null
            val g = board(r[0])?.let { gap(it, at) } ?: return@mapNotNull null
            if (g <= 2) g to p else null
        }.minByOrNull { it.first }?.second
    }
}
