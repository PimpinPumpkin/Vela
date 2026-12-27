package app.vela.core.phototext

/**
 * What picks the SOURCE language of an on-phone photo translation inside one script: the user's explicit choice, a letter
 * and word score over the text the reader found, and the languages of the place's country. [lines] are the reader's lines.
 */
data class LanguageHint(
    val explicit: String? = null,
    val countryLangs: List<String> = emptyList(),
    val lines: List<String> = emptyList(),
) {
    companion object { val NONE = LanguageHint() }
}

/** The languages (pack source codes) spoken in a country, main first, for the languages the catalog has a pack for. Pure. */
object OfflineCountryLanguages {
    private val table: Map<String, List<String>> = buildMap {
        fun put(langs: List<String>, vararg isos: String) { for (i in isos) put(i, langs) }
        put(listOf("lt"), "LT"); put(listOf("lv"), "LV"); put(listOf("et"), "EE"); put(listOf("pl"), "PL")
        put(listOf("cs"), "CZ"); put(listOf("sk"), "SK"); put(listOf("hu"), "HU"); put(listOf("ro"), "RO", "MD")
        put(listOf("hr"), "HR"); put(listOf("sl"), "SI"); put(listOf("sr", "hr"), "RS", "ME"); put(listOf("hr", "sr"), "BA")
        put(listOf("de"), "DE", "AT", "LI"); put(listOf("de", "fr", "it"), "CH"); put(listOf("nl", "fr", "de"), "BE")
        put(listOf("fr", "de"), "LU"); put(listOf("nl"), "NL", "SR"); put(listOf("fr"), "FR", "MC", "CA")
        put(listOf("es", "ca", "gl", "eu"), "ES"); put(listOf("ca", "es", "fr"), "AD")
        put(listOf("pt"), "PT", "BR", "AO", "MZ"); put(listOf("it"), "IT", "SM", "VA")
        put(listOf("sv"), "SE"); put(listOf("da"), "DK"); put(listOf("nb"), "NO"); put(listOf("fi", "sv"), "FI")
        put(listOf("is"), "IS"); put(listOf("tr"), "TR"); put(listOf("id"), "ID"); put(listOf("ms"), "MY", "BN")
        put(listOf("zh", "ms"), "SG"); put(listOf("zh"), "CN"); put(listOf("ja"), "JP")
        put(listOf("es"), "MX", "AR", "CL", "CO", "PE", "VE", "EC", "GT", "CU", "BO", "DO", "HN", "PY", "SV", "NI", "CR", "PA", "UY", "PR", "GQ")
        put(listOf("af"), "ZA", "NA"); put(listOf("tl"), "PH"); put(listOf("sq"), "AL", "XK")
        put(listOf("ru"), "RU", "KZ", "KG"); put(listOf("ru", "be"), "BY"); put(listOf("uk", "ru"), "UA"); put(listOf("bg"), "BG")
        put(listOf("ar"), "SA", "AE", "EG", "JO", "KW", "QA", "BH", "OM", "IQ", "LY", "YE", "SD", "SY"); put(listOf("ar", "fr"), "MA", "DZ", "TN", "LB")
        put(listOf("fa"), "IR"); put(listOf("hi", "mr", "ta", "te"), "IN"); put(listOf("ta"), "LK"); put(listOf("th"), "TH")
        put(listOf("el"), "GR"); put(listOf("el", "tr"), "CY"); put(listOf("ko"), "KR")
    }

    fun of(iso: String?): List<String> = iso?.trim()?.uppercase()?.let { table[it] }.orEmpty()
}

/**
 * A score per language from the letters and short common words of the text. Each language has characteristic letters (strong: only
 * that language or a close few use them; weak: shared with many) and very common words. A letter counts per occurrence, a word per
 * occurrence; languages without a profile never win. Pure; the profiles are deliberately small.
 */
object OfflineLanguageScore {
    private const val STRONG = 3.0
    private const val WEAK = 1.0
    private const val WORD = 2.0
    private const val WORD_1 = 1.0

    /** Needed to call a winner: at least [MIN_SCORE] and at least [MARGIN] times the runner-up. */
    const val MIN_SCORE = 6.0
    const val MARGIN = 1.5

    private class Profile(val strong: String, val weak: String, words: String) {
        val words: Set<String> = words.split(' ').filter { it.isNotEmpty() }.toSet()
    }

    private val profiles: Map<String, Profile> = mapOf(
        // English is told from the rest only for a reader of another language: its print needs no first step.
        "en" to Profile("", "", "the and with of or our served fresh fried grilled chicken beef pork fish soup salad rice tea coffee beer wine price open"),
        "lt" to Profile("ėįųū", "ąčęšž", "ir su iš nuo prie ar kaina sriuba mėsa žuvis kava arbata alus vynas salotos desertai gėrimai užkandžiai kepta pietūs"),
        "lv" to Profile("ģķļņāēī", "ūčšž", "un ar no uz zupa gaļa zivs kafija tēja alus vīns salāti deserti dzērieni cena karsts brokastis"),
        "et" to Profile("õ", "äöüšž", "ja ning koos supp liha kala kohv tee õlu vein salat magustoit joogid hind"),
        "pl" to Profile("łśźżćń", "ąęó", "i z w na do ze zupa mięso ryba kawa herbata piwo wino sałatka deser napoje cena obiad przystawki"),
        "cs" to Profile("řěů", "čšžťďňýáíéú", "a s se na je bez polévka maso ryba káva čaj pivo víno salát dezert nápoje cena hlavní jídla"),
        "sk" to Profile("ôľĺŕä", "čšžťďňýáíéú", "a s so na je bez polievka mäso ryba káva čaj pivo víno šalát dezert nápoje cena hlavné jedlá"),
        "hu" to Profile("őű", "áéíóöüú", "és a az egy leves hús hal kávé tea sör bor saláta desszert italok ár főételek előételek"),
        "ro" to Profile("ășțşţâî", "", "și cu de la supă carne pește cafea ceai bere vin salată desert băuturi preț"),
        "hr" to Profile("đ", "čćšž", "i uz s sa na juha meso riba kava čaj pivo vino salata desert pića cijena"),
        "sr" to Profile("đ", "čćšž", "i uz sa na supa meso riba kafa čaj pivo vino salata dezert piće cena"),
        "sl" to Profile("", "čšž", "in z s na ter juha meso ribe kava čaj pivo vino solata sladica pijače cena jedi predjedi"),
        "de" to Profile("ß", "äöü", "und mit der die das ein eine ohne oder vom von für suppe fleisch fisch kaffee tee bier wein salat nachtisch getränke preis vorspeisen hauptgerichte"),
        "fr" to Profile("çèêùâîôûœ", "éàë", "et avec de du des la le les au aux sans soupe viande poisson café thé bière vin salade dessert boissons prix entrées plats fromage"),
        "es" to Profile("ñ¿¡", "áéíóúü", "y con de del la el los las sin sopa carne pescado café té cerveza vino ensalada postre bebidas precio pollo"),
        "pt" to Profile("ãõ", "çáéíóúâêô", "e com de do da o os as sem sopa carne peixe café chá cerveja vinho salada sobremesa bebidas preço frango"),
        "it" to Profile("", "àèéìòù", "e con di del della il lo la i gli le senza zuppa carne pesce caffè tè birra vino insalata dolce dolci bevande prezzo primi secondi antipasti"),
        "ca" to Profile("·", "çàèéíòóú", "i amb de del la el els les pa sense sopa carn peix cafè te cervesa vi amanida postres begudes preu"),
        "gl" to Profile("", "ñáéíóú", "e con de do da o os as sen peixe cervexa viño sobremesa prezo caldo"),
        "nl" to Profile("", "ëï", "en met van de het een of zonder soep vlees vis koffie thee bier wijn salade dessert dranken prijs voorgerechten hoofdgerechten nagerechten"),
        "sv" to Profile("", "åäö", "och med av den det en ett utan eller soppa kött fisk kaffe te öl vin sallad efterrätt drycker pris förrätter varmrätter dagens"),
        "da" to Profile("æø", "å", "og med af den det en et uden eller suppe kød fisk kaffe te øl vin salat dessert drikkevarer pris forretter hovedretter"),
        "nb" to Profile("æø", "å", "og med av den det en et uten eller suppe kjøtt fisk kaffe te øl vin salat dessert drikke pris forretter hovedretter"),
        "fi" to Profile("", "äö", "ja kanssa tai ilman keitto liha kala kahvi tee olut viini salaatti jälkiruoka juomat hinta alkuruoat pääruoat"),
        "is" to Profile("þðæ", "áéíóúýö", "og með af súpa kjöt fiskur kaffi te bjór vín salat eftirréttur drykkir verð"),
        "tr" to Profile("ğışİ", "çöü", "ve ile çorba et balık kahve çay bira şarap salata tatlı içecekler fiyat ana yemekler başlangıçlar"),
        "id" to Profile("", "", "dan dengan sup daging ikan kopi teh bir anggur salad makanan minuman harga nasi ayam goreng tanpa atau yang tidak"),
        "ms" to Profile("", "", "dan dengan sup daging ikan kopi teh anggur salad makanan minuman harga nasi ayam goreng tanpa atau tiada boleh sahaja"),
        "af" to Profile("", "êëïôû", "en met die van 'n sonder of sop vleis vis koffie tee bier wyn slaai nagereg drankies prys"),
        "ru" to Profile("", "ыэё", "и с со из на для суп мясо рыба кофе чай пиво вино салат напитки горячие блюда цена"),
        "uk" to Profile("їєґ", "і", "та з із на для юшка м'ясо риба кава чай пиво вино салат напої страви ціна"),
        "be" to Profile("ў", "іыэё", "і з са на для суп мяса рыба кава гарбата піва віно салата напоі стравы"),
        "bg" to Profile("", "ъщ", "и с със от на за супа месо риба кафе чай бира вино салата напитки ястия цена"),
        "ar" to Profile("ةإ", "أ", "و مع من في على شوربة لحم سمك قهوة شاي عصير سلطة دجاج مشوي"),
        "fa" to Profile("پچژگ", "", "و با از در سوپ گوشت ماهی قهوه چای نوشیدنی سالاد مرغ کباب"),
        "hi" to Profile("", "", "और के का की में साथ दाल पनीर मसाला चाय भोजन रोटी"),
        "mr" to Profile("ळ", "", "आणि च्या चे ची मध्ये सह भाजी पोळी जेवण पदार्थ वडा"),
    )

    /** Score of every language in [langs] that has a profile (0.0 for no evidence). */
    fun scores(lines: List<String>, langs: Collection<String>): Map<String, Double> {
        val text = lines.joinToString("\n").lowercase()
        val tokens = text.split(Regex("[^\\p{L}\\p{M}']+")).filter { it.isNotEmpty() }
        val out = LinkedHashMap<String, Double>()
        for (l in langs) {
            val p = profiles[l] ?: continue
            var s = 0.0
            for (ch in text) {
                if (ch in p.strong) s += STRONG else if (ch in p.weak) s += WEAK
            }
            for (t in tokens) if (t in p.words) s += if (t.length == 1) WORD_1 else WORD
            out[l] = s
        }
        return out
    }

    /** The language that clearly wins among [langs], or null (no evidence, a tie, or two close languages). */
    fun clearWinner(lines: List<String>, langs: Collection<String>): String? {
        if (lines.isEmpty()) return null
        val ranked = scores(lines, langs).entries.sortedByDescending { it.value }
        val top = ranked.firstOrNull() ?: return null
        val second = ranked.getOrNull(1)?.value ?: 0.0
        return if (top.value >= MIN_SCORE && top.value >= MARGIN * second) top.key else null
    }
}

/** The order of the translator rows in Settings: installed first, then the phone's region languages, then the rest A to Z. Pure. */
object OfflinePackOrder {
    /** Rows shown before the "More languages" expander. */
    const val VISIBLE = 6

    fun order(translators: List<OfflineAddonPack>, installedIds: Set<String>, regionLangs: List<String>): List<OfflineAddonPack> {
        val byLabel = compareBy<OfflineAddonPack> { it.label.lowercase() }
        val installed = translators.filter { it.id in installedIds }.sortedWith(byLabel)
        val rest = translators.filter { it.id !in installedIds }
        val region = regionLangs.flatMap { l -> rest.filter { it.from == l } }.distinct()
        return installed + region + rest.filter { it !in region }.sortedWith(byLabel)
    }

    /** The rows before the expander and the rows under it. */
    fun split(ordered: List<OfflineAddonPack>): Pair<List<OfflineAddonPack>, List<OfflineAddonPack>> =
        ordered.take(VISIBLE) to ordered.drop(VISIBLE)
}
