package app.vela.ui.place

import app.vela.core.phototext.PhotoLine
import app.vela.core.phototext.PhotoQuad
import app.vela.core.phototext.PhotoText
import app.vela.core.phototext.PhotoTextAlignment
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The list's pairs for two photographed French menu pages, one folded and taken at an angle, through the whole layout and from the boxes the
 * reader itself gave; every price below was checked against the photo. Then the column rules on plain invented menus.
 */
class PhotoMenuPagesTest {
    private fun line(cx: Float, cy: Float, w: Float, h: Float, original: String, translated: String = "", turn: Float = 0f, paragraph: Int = -1, unsure: Boolean = false) =
        PhotoLine(PhotoQuad(cx, cy, w, h, turn), original, translated, 0L, 0L, PhotoTextAlignment.LEFT, paragraph = paragraph, unsure = unsure)

    /** Every row that has a price: its printed words (none for a price standing alone) and its prices. */
    private fun priced(rows: List<MenuRow>) = rows.filter { it.prices.isNotEmpty() }.map { r -> r.original.ifEmpty { r.text } + " = " + r.prices.joinToString(" ") { it.printed.ifEmpty { "(photo)" } } }.sorted()

    private fun page(name: String, w: Int, h: Int) = priced(all(name, w, h))

    private fun all(name: String, w: Int, h: Int): List<MenuRow> {
        val lines = javaClass.getResourceAsStream("/phototext/menu_$name.tsv")!!.bufferedReader().readLines().filterNot { it.startsWith("#") }.map {
            val f = it.split('\t')
            line(f[0].toFloat(), f[1].toFloat(), f[2].toFloat(), f[3].toFloat(), f[7], f[8], f[4].toFloat(), f[5].toInt(), f[6] == "1")
        }
        val read = PhotoText(lines, "fr", "en")
        val frame = MenuFrame.of(read, w, h)
        val pix = MenuPixels(IntArray(frame.frameW * frame.frameH) { -1 }, frame.frameW, frame.frameH)
        return PhotoMenuLayout(pix, 2.4f, { s, _, _ -> s.length * 0.5f }).plan(frame.level(read)).rows
    }

    @Test fun onAFoldedPageNoPriceMovesToAnotherDish() = assertEquals(
        listOf(
            " = 0,50", // its dish was not read
            " = 16,00 €", // under a wine and its producer
            " = 2.60", // its dish was not read
            " = 7.00 per piece", // its dish was not read
            "Andoullee e e Troy = 12.50",
            "Baba au rhum . = 5,00",
            "Bleu d'Auvergne.... = 2,90",
            "Boudin noir aux deux pon Poulet fermier röti Label = 9.80 10,60",
            "Camembert. = 2,90",
            "Champignons à la provençale = 2.60",
            "Choucroute alsacienne = 11.25",
            "Confit de canard pommes greaille Pièce Boucher grille, frites = 12.46 13.30",
            "Coupe Mont Blanc. ... = 4,10",
            "Dame blanche meringu... = 4,10",
            "Fromage blanc de campae. = 2,00",
            "Fromage blanc de campagne = 2,00 €",
            "Fromage blanc de campare Compote se poms.... = 2,00 2,00",
            "La Profiterole \"Chartier\" = 4,90",
            "La bouteille 75 cl = 32,00 €",
            "La coupe 10 cl = 6,00 €",
            "MENU SUGGESTION () = 15,1€",
            "Pommes anglaie... = 2,60",
            "Pont l'Evêque.. = 2,90",
            "Pommes frites. = 260",
            "Pommes greale.. = 2,60",
            "Poulet fermier rôti Label Rouge, frit Dessert : = 10,60 €",
            "Pruneaux au vn... = 4,00",
            "Pêche melba = 4,30",
            "Rocamadour.. = 2,90",
            "Salade de lentilles = 2,50 €",
            "Sorbet du jour citron rer.. = 3,90",
            "Spaghetti aeux légumes.. = 8.50",
            "bouche sauce poive fs = 12.30",
            "iSpaghetti à la bolognaise Tete de veau sauce Gribiche = 9.00 10,80",
        ).sorted(),
        page("tilted", 1280, 1707),
    )

    /** The folded page as a second reading gave it: the reader missed the price line of the second dish, and no price may move up into it. */
    @Test fun aMissedPriceLeavesItsDishWithoutOne() {
        val dishes = listOf("Beruf", "Boudin", "Spaghetti aux", "Spaghetti à", "Poulet fermier roti", "Saucisse", "Tête")
        val block = all("folded_missed", 1280, 1707).filter { r -> dishes.any { r.original.startsWith(it) } }
        assertEquals(
            listOf("10.20", "", "8.50", "9.00", "10,60", "7,00", "10,80"),
            block.sortedBy { r -> dishes.indexOfFirst { r.original.startsWith(it) } }.map { r -> r.prices.joinToString(" ") { it.printed } },
        )
    }

    @Test fun onAFlatPageEveryPriceHasItsDrink() = assertEquals(
        (listOf("Bas Armagnac Gelas", "Bénédictine..", "Calvados..", "Cognac Chartier VSOP..", "Cointreau....", "Get 27", "Kirsch pur....", "Mirabelle.", "Poie.", "Rhum..").map { "$it = 3,90" } + listOf(
            "Café expresso, décaféiné Lav = (photo)",
            "Cinsault IGP Pays d'Oc (Rosé). = 5,90 3,60",
            "Infusion, thé Dammann Frères Café crème = (photo) 2,30",
            "Merlot IGP Pays d'Oc.. = 5,90 3,60",
            "Montaudon brut Cuvée Charles Barr.. = 45,00",
            "Pichet de sangria 25 cl Pichet de sangria 50 cl = 3,20 euros 6,40 euros",
            "San Pellegrino. = 4,80 3,00",
            "Sauvignon blanc Vigne antique.... = 7,00 3,90",
            "Vittel.. = 4,80 3,00",
        )).sorted(),
        page("flat", 1280, 1700),
    )

    @Test fun columnHeadsReadAsTheirPricesDoAndALonePriceStaysInItsColumn() {
        val flat = all("flat", 1280, 1700).map { it.text }
        assertEquals(listOf("100cl", "50cl"), flat.filter { it == "100cl" || it == "50cl" })
        val folded = all("tilted", 1280, 1707)
        val lone = folded.indexOfFirst { r -> r.text.isEmpty() && r.prices.any { it.printed.startsWith("16,00") } }
        assertEquals("Pierre Gruber", folded[lone - 1].let { it.original.ifEmpty { it.text } })
    }

    /** The list of an upright menu of 1000 x 1000: names at the left, each a text of its own, and figures at [x]. */
    private fun menu(names: List<Pair<String, Int>>, prices: List<Pair<String, Int>>, x: List<Int> = listOf(600), more: List<PhotoLine> = emptyList()): List<String> {
        val dishes = names.map { (n, y) -> line(0.2f, y / 1000f, 0.2f, 0.02f, n) }
        val figures = prices.mapIndexed { i, (p, y) -> line(x[i % x.size] / 1000f, y / 1000f, 0.05f, 0.02f, p) }
        val entries = dishes.map { val b = MenuBox.of(it.quad, 1000, 1000); PhotoMenuEntry(it.original, it.original, b.bounds(), b.h, false, false, lines = listOf(b)) }
        return priced(PhotoMenuList.rows(PhotoText(dishes + figures + more, "fr", "en"), entries, 1000, 1000))
    }

    @Test fun anUprightMenuPairsStraightAcrossAndItsHeadingsTakeNothing() = assertEquals(
        listOf("Crepe = 6,00", "Onion soup = 7,50", "Sorbet = 3,00", "Trout = 14,00"),
        menu(listOf("Starters:" to 100, "Onion soup" to 140, "Mains:" to 200, "Trout" to 240, "Desserts:" to 300, "Sorbet" to 340, "Crepe" to 380), listOf("7,50" to 140, "14,00" to 240, "3,00" to 340, "6,00" to 380)),
    )

    @Test fun aListWithEachPriceUnderItsNameKeepsItsPairs() = assertEquals(
        listOf("Cider = 2,00", "Juice = 3,00", "Lemonade = 4,00"),
        menu(listOf("Cider" to 100, "Juice" to 180, "Lemonade" to 260), listOf("2,00" to 130, "3,00" to 210, "4,00" to 290), listOf(125)),
    )

    @Test fun eachOfTwoPriceColumnsPairsWithTheSameNames() = assertEquals(
        listOf("Cider = 3,00 5,00", "Juice = 2,00 4,00", "Lemonade = 2,50 4,50"),
        menu(
            listOf("Cider" to 100, "Juice" to 140, "Lemonade" to 180), listOf("3,00" to 100, "5,00" to 100, "2,00" to 140, "4,00" to 140, "2,50" to 180, "4,50" to 180), listOf(600, 700),
        ),
    )

    @Test fun pricesHalfWayBetweenTwoNamesGoToNoName() = assertEquals(
        listOf(" = 2,00", " = 3,00", " = 4,00"),
        menu(listOf("Cider" to 100, "Juice" to 140, "Lemonade" to 180, "Water" to 220), listOf("2,00" to 120, "3,00" to 160, "4,00" to 200)),
    )

    @Test fun leaderDotsSettleWhatTheDistancesCannot() = assertEquals(
        listOf("Cider = 2,00", "Juice = 3,00", "Lemonade = 4,00"),
        menu(
            listOf("Cider" to 100, "Juice" to 140, "Lemonade" to 180, "Water" to 220), listOf("2,00" to 120, "3,00" to 160, "4,00" to 200),
            more = listOf(line(0.43f, 0.11f, 0.26f, 0.02f, "........", turn = 4.4f)),
        ),
    )
}
