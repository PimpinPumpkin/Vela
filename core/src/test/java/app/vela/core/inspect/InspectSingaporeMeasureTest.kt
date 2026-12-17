package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The hit rate of the Singapore SAFE reader over 240 real restaurants as the map's own search returned them (twelve points, 20 per point),
 * each asked against the track-record reply the agency's page returned for its postal code on 2026-12-02. Prints one `SGM|` line per restaurant with the
 * listed business name it matched, and pins the hits a person reviewed.
 */
class InspectSingaporeMeasureTest {
    @Test fun hitsOverRealSingaporeRestaurants() {
        val replies = Json.parseToJsonElement(res("sg_replies.json")).jsonObject
        val http = InspectionHttp { url -> replies[url.substringAfter("postal_cd=")]?.let { """{"trackRecords":$it}""" } }
        val src = SfaSafeSource(http)
        val hits = ArrayList<String>()
        runBlocking {
            for ((i, e) in Json.parseToJsonElement(res("sg_measure.json")).jsonObject.getValue("Singapore").jsonArray.withIndex()) {
                val o = e.jsonObject
                val name = o["name"]!!.jsonPrimitive.content
                val addr = o["addr"]!!.jsonPrimitive.content
                val native = o["native"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull
                InspectionMatcher.lastMatch = null
                val r = src.lookup(name, addr, 1.3, 103.85) ?: native?.let { src.lookup(it, addr, 1.3, 103.85) }
                val listed = if (r != null) InspectionMatcher.lastMatch?.name else null
                println("SGM|$i|$name|$addr|$listed|${r?.grade}")
                if (listed != null) hits.add("$name|$listed")
            }
        }
        assertEquals(PINNED, hits)
    }

    private fun res(n: String) = InspectSingaporeMeasureTest::class.java.getResourceAsStream("/app/vela/core/inspect/$n")!!.bufferedReader(Charsets.UTF_8).readText()

    private val PINNED: List<String> = listOf(
        "Osteria Mozza Singapore|OSTERIA MOZZA",
        "Poulet + Brasserie - ION Orchard|Poulet + Brasserie",
        "MERCI MARCEL ORCHARD|MERCI MARCEL",
        "Cafe de Muse - The Restaurant|Cafe De Muse",
        "UYA Unagi Singapore (Landmark Orchard)|UYA",
        "Picolino Orchard|Picolino",
        "il Cielo|il Cielo",
        "Aburi-EN (Isetan Scotts)|ABURI EN",
        "FIRE | Argentinian Restaurant|FIRE",
        "Les Amis|LES AMIS RESTAURANT",
        "Bistro Du Vin|BISTRO DUVIN",
        "Centro Restaurant|Centro",
        "Fi Woodfire Thai ไฟ - Modern Thai Restaurant|Fi Woodfire Thai",
        "FLNT | Nikkei Restaurant & Bar|FLNT",
        "Paris Van Java|PARIS VAN JAVA",
        "Foura (Gardens By The Bay)|Foura",
        "BLOSSOM Restaurant|BLOSSOM RESTAURANT",
        "Marguerite|MARGUERITE/HORTUS",
        "CÉ LA VI Singapore|CE LA VI",
        "JC Seafood|JC SEAFOOD",
        "MERCI MARCEL CLUB STREET|MERCI MARCEL",
        "Cenzo: Australian Italian Restaurant & Bar (Club st)|Cenzo",
        "Sawasdee Thai Restaurant|Sawasdee Thai Restaurant",
        "Guccio Ristorante|GUCCIO RISTORANTE",
        "Bochinche - Argentine Steakhouse and Bar|BOCHINCHE",
        "Chico Loco (Amoy Street)|CHICO LOCO",
        "MODU High | Samgyetang Specialty Korean Restaurant | Amoy Street|Modu Samgyetang",
        "KITEN|Kiten & Jyu Sushi",
        "L'Angélus|L'ANGELUS FRENCH RESTAURANT",
        "Good Combo Hotpot & BBQ Chinatown|Good Combo Hotpot BBQ",
        "Folks Collective|FOLKS COLLECTIVE",
        "NOX - Dine in the Dark|NOX - Dine in the Dark",
        "Luke's Oyster Bar & Chop House|LUKE'S OYSTER BAR AND CHOP HOUSE",
        "Ayasofya Turkish Restaurant|AYASOFYA TURKISH RESTAURANT",
        "ZuZu Turkish and Mediterranean Restaurant|Zuzu Turkish & Mediterranean restaurant",
        "Anatolia Restaurant ( Turkish and Lebanese Food)|anatolia turkish and lebanese cuisine",
        "Miam Miam French Japanese Cafe Kitchen (Bugis Junction) All Day Dining|MIAM MIAM",
        "Poulet @ Bugis+|Poulet",
        "Xiao Long Kan Hotpot|XIAO LONG KAN HOTPOT",
        "MA MAISON|Ma Maison",
        "KULON|KULON",
        "Bulgogi Syo @ Bugis Junction|BULGOGI SYO",
        "Warung Leko|WARUNG LEKO",
        "Marutama Ramen (Bugis+)|Marutama Ra-men",
        "3 Meals a Day|3 Meals a day",
        "Seroja|Seroja",
        "The Gong by Drinks&Co. @ DUO Galleria|THE GONG BY DRINKS & CO",
        "Abu Mubarak Mandi Rice Restaurant (North Bridge Road)|ABU MUBARAK MANDI RICE",
        "The Tree Cafe (Century Square)|The Tree Cafe",
        "Abundance: Taiwanese Restaurant & Craft Beer Bar (Tampines)|Abundance",
        "Tonkotsu Kazan VOLCANO Ramen @ Century Square 豚骨火山ラーメン @ センチュリースクエア店|TONKOTSU KAZAN RAMEN",
        "Abu Mubarak Mandi Rice Restaurant (Tampines)|Abu Mubarak Mandi Rice (RIGHT PART OF)",
        "Damascus Delights Tampines|DAMASCUS DELIGHTS",
        "OPPA Bibimbap|OPPA BIBIMBAP",
        "Yakiniku Like (Tampines 1)|YAKINIKU LIKE",
        "Sushi Express - Century Square|Sushi Express",
        "Namu Bulgogi (Tampines 1)|NAMU BULGOGI",
        "Sanook Kitchen - Tampines 1|SANOOK KITCHEN",
        "Tongue Tip Lanzhou Beef Noodles 舌尖尖 (Century Square)|Tongue Tip Lanzhou Beef Noodles",
        "Casa Vostra - Tampines Mall|CASA VOSTRA",
        "PUTIEN Tampines Mall|Putien",
        "Ging Sun Ho King of Bun|GING SUN HO KING OF BUN",
        "Hakka Yu Jem|HAKKA YU",
        "Xi Men Jie 西门街 (West Gate) Wholesome Taiwanese Meals|XI MEN JIE",
        "Ajumma's Westgate|Ajumma's",
        "Poulet - Westgate|POULET",
        "Yakiniku Like (Westgate)|Yakiniku Like",
        "Mincheng Bibimbap 민정비빔밥 敏丁拌饭|MINCHENG BIBIMBAP",
        "TANYU Westgate|TANYU WESTGATE",
        "XW Western Grill - JEM|XW WESTERN GRILL",
        "He Jia Huan|HE JIA HUAN",
        "ASTONS Specialities @ Westgate|ASTONS SPECIALITIES",
        "JINJJA Chicken @ Westgate|JINJJA CHICKEN",
        "Monster Planet - Jem|MONSTER PLANET",
        "iSTEAKS @ Jem|iSTEAKS",
        "NEXT SHIKAKU|NEXT SHIKAKU",
        "Fat Belly Western Delight (Kim Keat)|Fat Belly Western Delight",
        "Little Pond 小鱼塘@One Holland Village|LITTLE POND",
        "Lau Wang Claypot Legacy @ One Holland Village|LAU WANG CLAYPOT LEGACY",
        "MERCI MARCEL EAST COAST|Merci Marcel",
        "Khao Hom By Rung Mama (Katong)|Khao Hom By Rung Mama",
        "Delhi Darbar Kitchen|Delhi Darbar Kitchen",
        "Butter & Spice Katong|Butter & Spice",
        "Tapout Craft Beers|Tapout",
        "Nyonyas & Gentlemen Restaurant|Nyonyas & Gentlemen",
        "Seoul Brother(Katong Square)|SEOUL BROTHER",
        "Lazy Sloth & Drunken Sloth|Lazy Sloth",
        "Humble Origins Coffee Roasters|Humble Origins Coffee Roasters",
        "George Town Tze Char and Craft Beer|George Town Tze Char and Craft Beer LLP",
        "Rico Rico (Clarke Quay)|RICO RICO",
        "MANAM|MANAM",
        "East Treasure Chinese Restaurant (東寶) Clarke Quay|EAST TREASURE CHINESE RESTAURANT",
        "Hanjip Korean Grill House|Hanjip",
        "Man Man Japanese Unagi (Clarke Quay)|UNAGI MAN MAN",
        "JUMBO Seafood - The Riverwalk|JUMBO SEAFOOD RIVERWALK",
        "Seafood Paradise|SEAFOOD PARADISE",
        "Kee's | Modern Asian Restaurant & Bar | Central|Kee's",
        "Oche Singapore|OCHE",
        "Zorba The Greek Taverna|Zorba The Greek Taverna",
        "Sanook Kitchen - Funan Mall|Sanook Kitchen",
        "Tiong Bahru Bakery|TIONG BAHRU BAKERY",
        "Poulet - Causeway Point|Poulet",
        "Takagi Ramen @ Woodlands|Takagi Ramen",
        "The Dim Sum Place @ Causeway Point|THE DIM SUM PLACE",
        "Aburi-EN (Causeway Point)|ABURI EN",
        "Dian Xiao Er (Causeway Point)|Dian Xiao Er",
        "Sanook Kitchen - Woods Square|SANOOK KITCHEN",
        "Kei Kaisendon @ Woods Square|KEI",
        "Eat 3 Bowls @ Causeway Point|EAT 3 BOWLS",
        "Tonkatsu ENbiton (Causeway Point)|TONKATSU ENBITON",
        "Yes! Tomato - Best Woodland Halal Western Food|YES! Tomato",
        "Xiang Xiang Hunan Cuisine 湘香湖南菜 @ Causeway Point|XIANG XIANG HUNAN CUISINE",
        "Siam Square Mookata - Best Mookata in Singapore|SIAM SQUARE MOOKATA",
        "Sukiya Gyudon • Curry (Woods Square)|SUKIYA",
        "Steak 99 Causeway Point|Steak 99",
        "Chicken Ka Kee|CHICKEN KA KEE",
        "Kott-Don 360 꽃돈360(花豚)| by Flower Pig 360 | PLQ Mall|KOTT-DON 360",
        "SO FUN3 三两粉 @ SingPost|SO FUN3",
        "Donburi King 爆爆王 (ばくばくおう) - PLQ|DONBURI KING",
        "Tipsy Bird Gastrobar|Tipsy Bird",
        "Twyst|Twyst",
        "Eat 3 Bowls @ Singpost|EAT 3 BOWLS",
        "89.7 Supper Club Pte Ltd|89.7 Supper Club Pte Ltd",
        "Genki Sushi Singpost|Genki Sushi",
        "Chimichanga Paya Lebar|Chimichanga Paya Lebar",
        "Super Sushi @ SingPost|SUPER SUSHI",
        "Supergreen (Paya Lebar Square)|Supergreen",
        "First Bowl Rice Kitchen Paya Lebar Square|First Bowl",
    )
}
