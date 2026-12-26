package app.vela.core.phototext

/**
 * The words of a translated menu: which figures of a printed line are its prices (they stay as photographed), which part of a
 * paragraph's translation belongs to which dish, and shorter wordings of a dish name that does not fit. Pure text rules.
 */
object PhotoMenuText {
    private const val MARK_BEFORE = "(?:US\\$|HK\\$|NT\\$|MOP\\$?|CA\\$|C\\$|A\\$|S\\$|R\\$|[\\$\u20AC\u00A3\u00A5\uFFE5\u20A9\u20AB\u20B9\u0E3F\u20BA\u20BD\u20B4\u20AA\u20B1]|(?<!\\p{L})(?:RMB|CHF|EUR|Rs\\.?|RM|Rp\\.?))"
    private const val MARK_AFTER = "(?:\u20AC|\u5186|\u5143|\uC6D0|won(?!\\p{L})|\u20AB|\u0111(?!\\p{L})|vnd|vn\u0111|\u043B\u0432\\.?|\u0435\u0432\u0440\u043E|kr\\.?(?!\\p{L})|z\u0142|TL(?!\\p{L})|\u20BA|\u0E3F|\u0E1A\u0E32\u0E17|\u0E1A\\.|\u0440\u0443\u0431\\.?|\u20BD|\u0440\\.|\u0440(?!\\p{L})|\u0433\u0440\u043D\\.?|EUR(?!\\p{L})|euros?(?!\\p{L})|Ft(?!\\p{L})|K\u010D|\u062C\\.?\u0645|\u0631\u064A\u0627\u0644|\u0631\u06CC\u0627\u0644|\u062F\u0631\u0647\u0645|\u0930\u0941\\.?|\u20B9|/-|,-|\\.-)"
    private const val WORD_AFTER = "(?:$MARK_AFTER|yuan|yen|dollars?|levs?|baht|rubles?|hryvnias?|lira|dong|pounds?|zlotys?|rupees?)"
    private val FIGURE = Regex(
        "(?:$MARK_BEFORE\\s?)?(?<![0-9])(?<![0-9][.,:])(?:[0-9]{1,4}\\s?[\u20AC\\$\u00A3]\\s?[0-9]{2}(?![0-9])|[0-9]{1,3}(?:[.,' ]?[0-9]{3})*(?:[.,][0-9]{1,2})?(?![0-9])(?:\\s?$MARK_AFTER)?)",
        RegexOption.IGNORE_CASE,
    )
    private val MARKED = Regex("$MARK_BEFORE|$MARK_AFTER", RegexOption.IGNORE_CASE)
    private val TOLD = Regex("(?:$MARK_BEFORE\\s?)?[0-9][0-9.,]*(?:\\s?$WORD_AFTER)?", RegexOption.IGNORE_CASE)
    private val CORE = Regex("[0-9][0-9.,' ]*")
    private val UNIT = Regex(
        "^\\s?(?:%|\u00B0|(?:kg|g|gr|mg|ml|cl|dl|l|lt|oz|lb|cm|mm|m|km|kcal|cal|min|h|uhr|am|pm|\u0433|\u0433\u0440|\u043C\u043B|\u043B|\u043A\u0433|\u0448\u0442|\u0441\u043C|pcs?|pz|\u4EBA|\u4F4D|\u500B|\u4E2A|\u4EF6|\u53F7|\u865F|\u756A|\u7A2E|\u79CD|\u5206|\u5E74|\u6708|\u65E5|\u6642|\u65F6|\uCE35|\uC778|\uAC1C|\uBA85|\uBC88|\u500D|\u672C|\u679A|\u8CAB|\u3064|\u968E|x|\u00D7)(?![a-zA-Z\uAC00-\uD7A3]))",
        RegexOption.IGNORE_CASE,
    )
    private val PHONE = Regex(
        "(?i)(?:^|[^\\p{L}])tel(?:[^\\p{L}]|$)|\u260E|\u96FB\u8A71|\u7535\u8BDD|\uC804\uD654|\\+[0-9][0-9 ()-]{6,}|[0-9]{3}[-. ][0-9]{3}[-. ][0-9]{4}|(?<![0-9])[0-9]{2,4}-[0-9]{3,4}-[0-9]{3,4}(?![0-9])|(?<![0-9])[0-9]{2}([ .])[0-9]{2}\\1[0-9]{2}\\1[0-9]{2}(?![0-9])|(?<![0-9])[0-9]{3}[-. ][0-9]{4}(?![0-9])",
    )

    fun letters(s: String): Int = s.count { it.isLetter() }

    /** Every script's digits as 0-9, one character for one, so an offset still fits the caller's text. */
    fun plainDigits(s: String): String = if (s.all { it.code < 0x600 }) s else buildString(s.length) {
        for (c in s) append(
            when {
                c.isDigit() -> '0' + Character.digit(c, 10)
                c == '\uFF0C' -> ','
                c == '\uFF0E' || c == '\u066B' -> '.'
                c == '\uFF04' -> '$'
                else -> c
            },
        )
    }

    /** Where a printed line holds its prices: [start, end) of each, currency mark included. A count, a weight, a year or a phone number is none. */
    fun prices(original: String): List<IntRange> {
        val s = plainDigits(original)
        if (PHONE.containsMatchIn(s)) return emptyList()
        val out = ArrayList<IntRange>()
        KANJI_PRICE.findAll(s).forEach { out += it.range }
        if (out.isNotEmpty()) return out
        for (r in figures(s)) {
            // "160-220" is one price, from and to.
            val last = out.lastOrNull()
            if (last != null && s.substring(last.last + 1, r.first).let { it.length <= 3 && it.trim() in RANGE }) out[out.size - 1] = last.first..r.last else out += r
        }
        // "\u06F3\u06F0 \u062C. \u062C.\u0645": the currency read twice is still the price.
        out.lastOrNull()?.let { r -> if (EGP_REST.matches(s.substring(r.last + 1)) && s.length > r.last + 1) out[out.size - 1] = r.first until s.length }
        return out
    }

    /** Whether a menu writes its prices with cents: then a bare whole number after a name is likely part of the name. */
    fun writesCents(originals: List<String>): Boolean {
        val all = originals.flatMap { o -> prices(o).map { plainDigits(o.substring(it.first, it.last + 1)) } }
        return all.count { CENTS.containsMatchIn(it) } * 2 > all.size
    }

    /** [prices], less a bare whole number right after a name ("Get 27") or of four figures (a register's number) on a menu that [writesCents]. */
    fun prices(original: String, cents: Boolean): List<IntRange> = prices(original).filterNot { r ->
        val before = original.substring(0, r.first)
        val figure = plainDigits(original.substring(r.first, r.last + 1))
        cents && figure.all { it.isDigit() } && (figure.length >= 4 || before.endsWith(' ') && before.trimEnd().lastOrNull()?.isLetter() == true)
    }

    private val CENTS = Regex("[.,][0-9]{2}(?![0-9])")
    private val EGP_REST = Regex("[\\s.]*(?:\u062C[\\s.]*)+\u0645?[\\s.]*")
    private val RANGE = setOf("-", "\u2013", "~", "\uFF5E", "\u301C")

    private val DATE = Regex("(?:19|20)[0-9]{2}([./-])[0-9]{1,2}\\1[0-9]{1,2}|(?:19|20)[0-9]{2}\u5E74")

    private fun figures(given: String): List<IntRange> {
        val s = DATE.replace(given) { " ".repeat(it.value.length) } // the camera's date stamp is no price
        val out = ArrayList<IntRange>()
        for (m in FIGURE.findAll(s)) {
            val a = m.range.first
            var b = m.range.last + 1
            while (b > a && s[b - 1] == ' ') b--
            val t = s.substring(a, b)
            val core = CORE.find(t)?.value?.trimEnd(' ', '.', ',', '\'') ?: continue
            val marked = MARKED.containsMatchIn(t)
            val cents = Regex("[.,][0-9]{2}$").containsMatchIn(core)
            val before = s.substring(0, a); val after = s.substring(b)
            // "48/\u4F8B": what stands before a slash and a unit is a price without its mark.
            if (!marked && after.firstOrNull()?.let { it == '/' || it == '\uFF0F' } == true && unit(after.trim()) != null) { out += a until b; continue }
            if (!marked) {
                if (before.isNotEmpty() && before.last() in "+#:") continue
                if (UNIT.containsMatchIn(after)) continue
                if (before.count { it == '(' || it == '\uFF08' } > before.count { it == ')' || it == '\uFF09' }) continue
            }
            if (after.startsWith("%")) continue
            if (marked || cents) { out += a until b; continue }
            val n = core.count { it.isDigit() }
            if (n > 1 && core[0] == '0') continue // "024": the dish's number
            if (n !in 2..6 || (before.isNotEmpty() && before.last() in 'A'..'z' && before.last().isLetter())) continue
            if (n == 4 && letters(s) == 0 && !marked && !cents && core.none { !it.isDigit() } && core.toInt() in 2015..2035) continue // "2026" over a New Year menu
            if (letters(s) == 0) {
                if (Regex("\\W*[0-9]{1,3}(?:[., ]?[0-9]{3})*(?:\\s?[-\u2013~\uFF5E\u301C]\\s?[0-9]{1,3}(?:[., ]?[0-9]{3})*)?\\W*").matches(s.trim())) out += a until b
                continue
            }
            // "300" run into the next dish's name by the reader: the price of the one before.
            if (n >= 3 && before.none { it.isLetter() } && core.none { it == '.' } && after.firstOrNull()?.let { it.code >= 0x3040 } == true && unit(after) == null) { out += a until b; continue }
            if (letters(after) == 0 && !(n == 4 && core.filter { it.isDigit() }.toInt() in 1900..2100)) out += a until b
        }
        return out
    }

    /** A price in Chinese numerals, as wooden menu tags write it: digit by digit or with tens, hundreds, thousands. */
    private val KANJI_PRICE = Regex("[一二三四五六七八九〇○零十百千万]{2,}\\s?[円元]")

    private fun kanji(s: String): Double? {
        val digits = "〇一二三四五六七八九"
        fun digit(c: Char) = if (c == '○' || c == '零') 0 else digits.indexOf(c)
        if (s.none { it in "十百千万" }) return s.map { digit(it) }.joinToString("").toDoubleOrNull()
        var sum = 0.0; var one = 0.0
        for (c in s) {
            val unit = when (c) { '十' -> 10.0; '百' -> 100.0; '千' -> 1000.0; '万' -> 10000.0; else -> 0.0 }
            if (unit > 0) { sum += (if (one == 0.0) 1.0 else one) * unit; one = 0.0 } else one = one * 10 + digit(c)
        }
        return sum + one
    }

    /** The amount a figure writes, whatever its marks. */
    fun amount(figure: String): Double? {
        val s = plainDigits(figure)
        KANJI_PRICE.find(s)?.let { return kanji(it.value.dropLast(1).trim()) }
        Regex("([0-9]{1,4})\\s?[\u20AC\\$\u00A3]\\s?([0-9]{2})(?![0-9])").find(s)?.let { return (it.groupValues[1] + "." + it.groupValues[2]).toDoubleOrNull() }
        val c = CORE.find(s)?.value?.trim(' ', '.', ',', '\'')?.replace(" ", "")?.replace("'", "") ?: return null
        val m = Regex("(.*?)[.,]([0-9]{1,2})").matchEntire(c)
        return if (m != null) (m.groupValues[1].filter { it.isDigit() }.ifEmpty { "0" } + "." + m.groupValues[2]).toDoubleOrNull()
        else c.filter { it.isDigit() }.toDoubleOrNull()
    }

    /** [translated] cut at the original's prices in their order (one part more than there are [amounts]); null when one is not in it. */
    fun cutAtPrices(translated: String, amounts: List<Double?>): List<String>? {
        val t = plainDigits(translated)
        val parts = ArrayList<String>()
        var pos = 0
        for (v in amounts) {
            val hit = TOLD.findAll(t, pos).firstOrNull { m -> val x = amount(m.value); x != null && v != null && kotlin.math.abs(x - v) < 0.001 } ?: return null
            var b = hit.range.last + 1
            while (b > hit.range.first && t[b - 1] in " ,.") b--
            TO.find(t.substring(b))?.let { b += it.value.length }
            parts += translated.substring(pos, hit.range.first)
            pos = b
        }
        return parts + translated.substring(pos)
    }

    private val TO = Regex("^\\s?[-\u2013~]\\s?(?:$MARK_BEFORE\\s?)?[0-9][0-9.,]*(?:\\s?$WORD_AFTER)?")

    /** A line's translation without any figure that reads as a price. */
    fun withoutPrices(t: String): String = TOLD.replace(plainDigits(t), " ")

    val LEADER = Regex("[.\u2026\u00B7\u30FB\u2027\u3002_\\-\u2013\u2014]{3,}|(?:\\s[.\u00B7\u2022]){3,}")
    private val INVISIBLE = Regex("[\u200B-\u200F\uFEFF]")
    private const val EDGE = " ,;:\u00B7\u2022\u30FB*\u2605\u2606\u25CF\u25CB\u25A0\u25A1\u25C6\u25C7|/-\u2013\u2014\u300C\u300D\u300E\u300F\u3010\u3011\u3008\u3009\u300A\u300B\"\u201C\u201D\u2517\u2026<>"

    fun tidy(raw: String): String {
        var t = LEADER.replace(INVISIBLE.replace(raw, ""), " ")
        t = t.replace(Regex("\\s+"), " ").trim()
        t = t.replace(Regex("\\s+([,.;:!?)])"), "$1").replace(Regex("([(])\\s+"), "$1")
        t = t.trimStart('.').trim { it in EDGE }.replace('\u30FB'.toString(), ", ")
        // A bracket that lost its partner to the other side of a price.
        if (t.count { it == '(' } > t.count { it == ')' } && t.endsWith("(")) t = t.dropLast(1).trim()
        if (t.startsWith(")")) t = t.drop(1).trim()
        return t
    }

    fun nice(raw: String): String = tidy(raw).replaceFirstChar { it.uppercaseChar() }

    /** One wording of a name; [level] 0 the whole text, 1 abbreviations, 2 the plain words the bracket holds, 3 fillers out, 4 the dish alone,
     * 5 one word of it, 6 a sentence without its later clauses. */
    class Wording(val level: Int, val text: String)

    private val ABBREVIATIONS = listOf(
        "served with|accompanied by|together with|with" to "w/", "and" to "&", "including" to "incl.", "pieces" to "pcs", "piece" to "pc", "persons?" to "pers.",
        "people" to "ppl", "minutes" to "min", "approximately" to "approx.", "grams?" to "g",
        "two-head(?:ed)?" to "2-head", "three-head(?:ed)?" to "3-head", "four-head(?:ed)?" to "4-head", "five-head(?:ed)?" to "5-head", "six-head(?:ed)?" to "6-head", "eight-head(?:ed)?" to "8-head", "ten-head(?:ed)?" to "10-head",
    ).map { (a, b) -> Regex("(?i)(?<![\\p{L}-])(?:$a)(?![\\p{L}-])") to b }
    private val FILLER = Regex("(?i)(?<![\\p{L}-])(?:the|a|an|our|your|some|very|delicious|special|premium|authentic|traditional|homemade|home-made|house-made|freshly|selected|signature|classic|famous|style|flavou?red|flavou?r|please)(?![\\p{L}-]) ?")
    private val NUMBERS = Regex("(?i)[0-9][0-9:.,/-]*[0-9]|[0-9]|\\S*(?:www\\.|@)\\S*")
    private val FOR_PEOPLE = Regex("(?i)^for ([0-9]+)(?: or more|( ?\\+))? (?:people|persons|pers\\.|ppl)$")
    private val FOOD = ("bean curd knuckle moss pepper broth flowers soup rice noodles noodle beef pork chicken duck goose fish shrimp shrimps prawn prawns crab lobster abalone squid octopus tofu egg eggs salad cake cakes tea coffee beer wine sake juice pizza pasta bread sandwich " +
        "dumplings wontons curry steak ribs sausage sausages ham bacon cheese potatoes potato fries vegetables mushrooms kale spinach cabbage tomato tomatoes eggplant onion onions garlic burger burgers kebab skewers lamb mutton veal pancake " +
        "pancakes omelet omelette stew hotpot porridge congee bun buns roll rolls toast dessert fruit milk water cola soda lemonade oyster oysters mussels clams scallops eel salmon tuna cod bass bream mackerel sardines anchovies trout " +
        "tripe liver tongue meatballs meatball schnitzel risotto gnocchi lasagna ravioli spaghetti ramen udon soba sushi sashimi tempura gyoza bibimbap kimchi bulgogi pho tacos burrito nachos paella tapas olives beans lentils chickpeas " +
        "hummus falafel yogurt butter honey jam chocolate croissant brownie pudding tiramisu cheesecake cider whisky whiskey vodka rum gin brandy cognac cocktail latte espresso cappuccino snacks drinks breakfast lunch dinner dishes hamburger hamburgers flounder squab gizzard gizzards celery cucumber cauliflower broccoli cutlet cutlets offal meat turtle fruits fruit syrup dosa halva semolina banana croquette croquettes trout herring kale leek tuna abalone webs intestines greens sprouts vermicelli brisket shank wings gnocchi fillet").split(' ').toSet()

    /** Whether one English word names food or drink by itself. */
    fun names(word: String): Boolean = word.lowercase().trim { !it.isLetter() }.let { it in FOOD || it in MenuGlossary.heads }

    private val CONTACT = Regex("(?i)[0-9]{3}[-. ]?[0-9]{4}|[0-9]{1,2}[:.][0-9]{2} ?(?:am|pm|-|to|–)|www\\.|@|(?:^| )tel(?:ephone)?\\b|(?:^| )phone\\b")
    private val NOTE = Regex("(?i)[0-9]|^(?:for|per|serves|large|small|medium|hot|cold|or|optional|each|seasonal|half|whole)(?!\\p{L})")
    private val AFTER_DISH = Regex("(?i)\\s*[;:]\\s|\\s+(?:w/|in|on|over|from|for|by|to|at|as|or|which|that|served|topped|cooked|made|incl\\.)\\s|\\s*\\(")
    /** Words that say how a dish is cut, cooked or praised, not what it is: the first to go. */
    private val LIGHT = ("stir-fried deep-fried pan-fried braised steamed boiled roasted grilled baked marinated mixed assorted fresh hot crispy spicy stewed smoked homemade saut\u00E9ed slices sliced slice cubes cubed pieces " +
        "salt abundant fragrant dried shredded minced diced chopped small large big seasonal various handmade golden tender soft whole half traditional original special selected imported local organic juicy fragrant savory delicious cooked crunchy creamy strips strip chunks bits").split(' ').toSet()
    private val SMALL = setOf("a", "an", "the", "of", "and", "with", "in", "on", "to", "for", "or", "by", "at", "from", "&", "w/")

    /**
     * The wordings of [raw] from the full one down. A poem of a name with the dish in a bracket gives the dish; then the words go that say
     * how it is cut and cooked, then what it is served with. Every wording keeps the figures, and all the food its first part names: "Black
     * moss & oysters", never "Black moss". A text that names no food (a title, a sentence) has no short form but its whole clauses.
     */
    fun wordings(raw: String): List<Wording> {
        val t = nice(raw)
        val out = arrayListOf(Wording(0, t))
        val told = NUMBERS.findAll(t).map { it.value }.toList()
        var amount = "" // "(180 g)", "(2+ pp)": a short bracket with figures stays with every wording
        var keep = emptyList<String>()
        val plenty = foods(t).size >= 2
        fun add(level: Int, x: String) {
            val n = nice(x.split(' ').dropLastWhile { it.isEmpty() || it.trim(',') in SMALL }.joinToString(" ") + amount) // never "Cucumber in"
            if (' ' !in n && plenty) return // "Pork" for "Shredded pork with peppers" says too little
            if (n.length >= 3 && n.length < out.last().text.length && told.all { it in n } && keep.all { k -> n.contains(k, ignoreCase = true) }) out += Wording(level, n)
        }
        fun short(x: String) = ABBREVIATIONS.fold(x) { s, (a, b) -> a.replace(s, Regex.escapeReplacement(b)) }
        add(1, short(t))
        if (CONTACT.containsMatchIn(t)) return out // a telephone line or opening hours: nothing of it can go
        var base = t
        BRACKET.matchEntire(t)?.takeIf { t.split(' ').size <= 14 }?.let { m ->
            val name = m.groupValues[1]; val inner = m.groupValues[2]
            if (inner.any { it.isDigit() }) amount = " (" + (FOR_PEOPLE.matchEntire(inner)?.let { it.groupValues[1] + (if ("more" in inner || '+' in inner) "+" else "") + " pp" } ?: short(inner)) + ")"
            val dish = !NOTE.containsMatchIn(inner) && ',' !in inner && (foods(inner).isNotEmpty() || (' ' in inner && foods(name).isEmpty()))
            base = if (dish) inner.replace(INNER_WITH, "") else name
            if (amount.isNotEmpty()) add(1, base) else add(2, base)
            add(2, short(base))
        }
        val lean = FILLER.replace(short(base), "").replace(SPACES, " ").trim()
        val first = AFTER_DISH.find("$lean ")?.range?.first?.takeIf { it >= 4 }?.let { lean.substring(0, it) } ?: lean
        keep = foods(first)
        val sentence = lean.split(' ').size > 9
        add(3, lean)
        if (sentence) {
            var x = lean
            while (true) { val cut = CLAUSE.findAll(x).lastOrNull { it.range.first >= 12 } ?: break; x = x.substring(0, cut.range.first); add(6, x) }
            return out // of a sentence only whole clauses go: words taken out of its middle leave nonsense
        }
        fun lighten(level: Int, x: String) {
            val w = x.split(' ').filter { it.isNotEmpty() }.toMutableList()
            var k = 0
            while (k < w.size && w.size > 1) {
                if (w[k].lowercase().trim(',') in LIGHT && w.getOrNull(k + 1) != "of") { w.removeAt(k); if (k == 0 && w[0] in SMALL) w.removeAt(0); add(level, w.joinToString(" ")) } else k++
            }
            if (keep.isEmpty()) return
            // Then every word that is no food, from the front: "Braised Taiwanese beef noodle soup" ends as "Beef noodle soup".
            k = 0
            while (k < w.size && w.size > 2) { // "Seafood soup" does not end as "Soup"
                if (names(w[k]) || w[k] in SMALL || w.getOrNull(k + 1) == "of") { k++; continue }
                w.removeAt(k)
                while (k == 0 && w.size > 1 && w[0] in SMALL) w.removeAt(0)
                add(level + 1, w.joinToString(" "))
            }
        }
        lighten(3, lean)
        val all = foods(lean)
        if (all.size in 2..3) add(4, all.joinToString(" & "))
        if (keep.isEmpty() && !sentence && amount.isEmpty()) { // no food in it: its last two words at the least ("Reunion Feast")
            val w = first.split(' ').filter { it.isNotEmpty() }.toMutableList()
            if (w.all { it[0].isUpperCase() }) while (w.size > 2) { w.removeAt(0); add(5, w.joinToString(" ")) }
        }
        if (first.length < lean.length && !sentence && (keep.isNotEmpty() || first.split(' ').size >= 3)) { add(4, first); lighten(4, first) }
        return out
    }

    private val BRACKET = Regex("^(.{3,}?)\\s*[(\uFF08](.+?)[)\uFF09]?\\s*$")
    private val INNER_WITH = Regex("(?i)^(?:with|includes?|including|contains?)\\s+")
    private val SPACES = Regex("\\s+")
    private val CLAUSE = Regex("[.;!?]\\s")

    /**
     * "I put it in and put it in", "Reduce source", "It's a manga theme": a translation that is no dish and no notice, made from print whose
     * letters hardly ever stand together on a menu, is a misreading and not told. Food words, names and figures are never taken for one.
     */
    fun misread(translated: String, original: String, lang: String): Boolean {
        val t = nice(translated)
        if (RUDE.containsMatchIn(t)) return true
        if (t.split(' ').size > 9 || !NO_DISH.containsMatchIn(t) || foods(t).isNotEmpty() || CONTACT.containsMatchIn(t)) return false
        return (MenuGlossary.known(original, lang) ?: 1f) < 0.34f
    }

    private val NO_DISH = Regex("(?i)^(?:i|it'?s|it is|he|she|we|they|this is|that'?s|came|went|leave|move|put|reduce|when|before)(?!\\p{L})")
    /** Swearing, slurs and sexual words: a menu prints none, so a translation with one is a mistranslation and the print is shown instead. */
    private val RUDE = Regex("(?i)(?<!\\p{L})(?:bullshit|shit|fuck\\w*|motherfuck\\w*|crap|sluts?|whores?|hookers?|bitch(?:es)?|bastards?|cunts?|puss(?:y|ies)|dicks?|cocks?|penis(?:es)?|vaginas?|tits|boobs?|" +
        "arse(?:holes?)?|assholes?|wank\\w*|twats?|bollocks|nigg\\w+|faggots?|retard(?:ed|s)?)(?!\\p{L})")

    /** The food words of [t], each once, in their order. */
    private fun foods(t: String): List<String> = t.split(' ', '/', ',', '-').map { it.trim { c -> !c.isLetter() } }.filter { it.length >= 3 && it.lowercase() !in LIGHT && names(it) }.distinct()

    /** What a price buys, by the few printed letters after it. Longer keys first where one holds another. */
    private val UNITS = listOf(
        "portion" to "\u4EFD|\uC778\uBD84|\u4EBA\u524D|ph\u1EA7n|su\u1EA5t|porsiyon|raci\u00F3n|porci\u00F3n|por\u00E7\u00E3o|porzione|portion|\u043F\u043E\u0440\u0446\u0438\u044F|\u043F\u043E\u0440\u0446|\u03BC\u03B5\u03C1\u03AF\u03B4\u03B1",
        "person" to "\u4F4D\u7528|\u4F4D|\u5BA2|\u4EBA|\uBA85|\uC778|\u0E04\u0E19|ng\u01B0\u1EDDi|ki\u015Fi|personne|pers\\.?|persona|person|pessoa|\u0447\u0435\u043B\\.?|\u0644\u0644\u0634\u062E\u0635|\u03AC\u03C4\u03BF\u03BC\u03BF",
        "each" to "\u96BB|\u53EA|\u6761|\u689D|\u5C3E|\uB9C8\uB9AC|con|each|ea\\.?", "half" to "\u534A\u96BB|\u534A\u53EA|\u534A|\u00BD|half",
        "pot" to "\u7172|\u934B|\u9505|\u58FA|\u58F6", "bowl" to "\u7897|\uADF8\uB987|t\u00F4|b\u00E1t", "cup" to "\u676F|\uC794|ly|c\u1ED1c|bardak", "glass" to "\u0E41\u0E01\u0E49\u0E27|verre|bicchiere|glas|copa|vaso",
        "bottle" to "\u74F6|\u6A3D|\uBCD1|\u0E02\u0E27\u0E14|chai|\u015Fi\u015Fe|bouteille|bottiglia|botella|flasche|garrafa",
        "plate" to "\u76E4|\u76D8|\u789F|\u76BF|\u788C|\uC811\uC2DC|\u0E08\u0E32\u0E19|\u0111\u0129a|d\u0129a|tabak|assiette|piatto|plato|teller",
        "piece" to "\u4EF6|\u500B|\u4E2A|\u584A|\u5757|\u7C92|\u7247|\u679A|\u500B|\u3053|\uAC1C|\u0E0A\u0E34\u0E49\u0E19|c\u00E1i|mi\u1EBFng|adet|pi\u00E8ce|pezzo|pieza|unidad|unid\\.?|unidade|pza\\.?|st\u00FCck|stk\\.?|\u0448\u0442\\.?|\u0431\u0440\\.?|\u0642\u0637\u0639\u0629|\u03C4\u03B5\u03BC\\.?|pc|pcs|piece",
        "skewer" to "\u4E32|\u672C|\u0E44\u0E21\u0E49|xi\u00EAn", "pound" to "\u78C5|lbs?\\.?", "catty" to "\u65A4", "kg" to "\u516C\u65A4|kg|kilo|\u043A\u0433|\u03BA\u03B9\u03BB\u03CC", "dozen" to "\u6253|docena|douzaine",
        "basket" to "\u7C60|\u7B3C", "order" to "\u4F8B|\u53EB", "set" to "\u5957|\uC138\uD2B8|set",
    ).map { (en, printed) -> en to Regex("(?i)^[\\s/\uFF0F(\uFF08]*(?:\u6BCF|\u4E00|\u6BD4|1|al|la|le|per|par|pro|por|\u0437\u0430|b\u1EA1n)?\\s*(?:$printed)[\\s)\uFF09\u8D77\u7528,.\uFF0C\u3002\u3001]*$") }

    /** The unit at the head of what follows a price, and where it ends; more may stand behind it ("/\u7172\uFF08\u56DB\u4F4D\u7528\uFF09"). */
    fun unitHead(rest: String): Pair<String, Int>? {
        unit(rest)?.let { return it to rest.length }
        for (k in 1 until rest.length) if (rest[k] in " (\uFF08" && rest.take(k).any { it.isLetter() }) return unit(rest.take(k))?.let { it to k }
        return null
    }

    /** The unit a printed scrap after a price means ("/\u4EFD" a portion), or null when it is something else. */
    fun unit(original: String): String? = if (original.isBlank() || original.length > 14) null else UNITS.firstOrNull { it.second.containsMatchIn(plainDigits(original)) }?.first

    private val PER = Regex("^\\s*(?:[/\uFF0F]|per |each)")

    /** True for the few letters after a price that say what it buys ("/piece"). */
    fun isPer(original: String): Boolean = unit(original) != null || (original.trim().length <= 10 && PER.containsMatchIn(original))

    private val UNIT_WORDS = Regex("(?i)^[\\s/.,;(]*(?:(?:per|a|an|one|1)\\s+)?(?:portions?|servings?|persons?|people|passenger|pieces?|pcs?|each|half|pots?|bowls?|cups?|glass(?:es)?|bottles?|plates?|dish(?:es)?|skewers?|pounds?|catt(?:y|ies)|jin|kg|kilo(?:gram)?s?|dozen|basket|order|copies|copy|share|set|only|bird|head)(?!\\p{L})[\\s.,;)]*")

    /** The words after a unit that was translated by itself. */
    fun afterUnit(words: String): String = UNIT_WORDS.replaceFirst(words, "")

    fun per(raw: String): String = tidy(raw).lowercase().replace(Regex("^(?:per|/|a|one)\\s+"), "").trim(' ', '/')

    private val SHORT_PER = mapOf("person" to "pp", "people" to "pp", "piece" to "pc", "pieces" to "pc", "each" to "ea", "portion" to "ptn", "serving" to "srv", "half" to "\u00BD", "bottle" to "btl", "pound" to "lb", "plate" to "pl", "skewer" to "sk", "order" to "ord")

    /** The unit after a price with its slash, whole and short. */
    fun perWordings(raw: String, original: String): List<Wording> {
        val whole = per(raw).ifEmpty { unit(original).orEmpty() }
        val head = whole.substringBefore(' ')
        return listOfNotNull(whole, head, SHORT_PER[head]).filter { it.isNotEmpty() }.distinct().mapIndexed { i, t -> Wording(minOf(i, 1), "/$t") }
    }

    /** "(for four people)" as a menu writes it. */
    fun people(bracket: String): String = Regex("(?i)\\((?:for |serves )?(\\w+)(?: or more)? (?:people|persons?)\\)").matchEntire(bracket.trim())?.let { "(${COUNTS[it.groupValues[1].lowercase()] ?: it.groupValues[1]} pp)" } ?: bracket.trim()
    private val COUNTS = mapOf("one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5", "six" to "6", "eight" to "8", "ten" to "10")

    private val FIGURES = Regex("(?:$MARK_BEFORE\\s?)?[0-9][0-9.,/]*[0-9]|[0-9]")

    /** The translation without figures its own print does not have: another line's price, dealt here by the translator, is never repeated as this one's. */
    fun printedOnly(translated: String, original: String): String {
        val o = plainDigits(original)
        if (o.any { it in "\u4E00\u4E8C\u4E09\u56DB\u4E94\u516D\u4E03\u516B\u4E5D\u5341\u767E\u5343\u534A\u534A\u5169\u4E24\u53CC" }) return translated
        val have = Regex("[0-9]+").findAll(o).map { it.value }.toList(); val all = have.joinToString("")
        return FIGURES.replace(plainDigits(translated)) { m -> if (Regex("[0-9]+").findAll(m.value).all { it.value in have || it.value in all }) m.value else "" }
    }

    /** The unit as the list writes it beside its price: "26.00 per portion", "13 each". */
    fun perWords(raw: String, original: String): String = (unit(original) ?: per(raw)).let { if (it.isEmpty() || it == "each" || it == "half") it else "per $it" }
}
