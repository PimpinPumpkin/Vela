package app.vela.ui.place

import app.vela.core.phototext.PhotoLine
import app.vela.core.phototext.PhotoQuad
import app.vela.core.phototext.PhotoText
import app.vela.core.phototext.PhotoTextAlignment
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * The list's prices on a photographed French menu, box by box: each line is given by the middle of its left and right end on a 720 x 1604
 * picture. The page is tilted and bent, so its rows slant by different amounts.
 */
class PhotoMenuPairTest {
    private class Print(val original: String, val line: PhotoLine, val box: MenuBox)

    private fun print(original: String, x0: Float, y0: Float, x1: Float, y1: Float): Print {
        val q = PhotoQuad((x0 + x1) / 2f / 720f, (y0 + y1) / 2f / 1604f, hypot(x1 - x0, y1 - y0) / 720f, 13f / 1604f, Math.toDegrees(atan2(y1 - y0, x1 - x0).toDouble()).toFloat())
        return Print(original, PhotoLine(q, original, "", 0L, 0L, PhotoTextAlignment.LEFT), MenuBox.of(q, 720, 1604))
    }

    /** The list's rows as "words" to their prices; every line with words is a text of its own, as the layout hands them over. */
    private fun list(prints: List<Print>, asPrinted: Print? = null): Map<String, List<String>> {
        val entries = prints.filter { p -> p !== asPrinted && p.original.count { it.isLetter() } >= 3 && '€' !in p.original }.map { p ->
            val b = p.box.bounds()
            PhotoMenuEntry(p.original, p.original, b, p.box.h, false, false, lines = listOf(p.box))
        }
        val rows = PhotoMenuList.rows(PhotoText(prints.map { it.line }, "fr", "en"), entries, 720, 1604)
        return rows.groupBy { it.text }.mapValues { e -> e.value.flatMap { r -> r.prices.map { it.printed } } }
    }

    private val wine = print("FRENCH CANCAN Vin mousseux blanc bio", 111f, 616f, 286f, 635f)
    private val cup = print("La coupe 10 cl", 124f, 638f, 189f, 645f)
    private val cupPrice = print("6,00 €", 260f, 651f, 286f, 654f)
    private val bottle = print("La bouteille 75 cl", 120f, 655f, 201f, 663f)
    private val bottlePrice = print("32,00 €", 256f, 668f, 288f, 670f)
    private val set = listOf(
        print("MENU SUGGESTION (15,1€)", 114f, 699f, 289f, 713f),
        print("Entrée :", 86f, 718f, 122f, 721f),
        print("Salade de lentilles", 84f, 729f, 160f, 733f), print("2,50 €", 269f, 740f, 293f, 742f),
        print("Plat :", 83f, 749f, 107f, 751f),
        print("Poulet fermier rôti Label Rouge, frit", 81f, 759f, 233f, 766f), print("10,60 €", 269f, 770f, 297f, 772f),
        print("Dessert :", 80f, 781f, 123f, 784f),
        print("Fromage blanc de campagne", 78f, 793f, 206f, 796f), print("2,00 €", 276f, 802f, 299f, 803f),
    )

    @Test fun onATiltedPageEachPriceStaysOnItsOwnLine() {
        val rows = list(listOf(wine, cup, cupPrice, bottle, bottlePrice) + set)
        assertEquals(listOf("6,00 €"), rows["La coupe 10 cl"])
        assertEquals(listOf("32,00 €"), rows["La bouteille 75 cl"])
        assertEquals(emptyList<String>(), rows[wine.original])
        assertEquals(listOf("2,50 €"), rows["Salade de lentilles"])
        assertEquals(listOf("10,60 €"), rows["Poulet fermier rôti Label Rouge, frit"])
        assertEquals(listOf("2,00 €"), rows["Fromage blanc de campagne"])
        for (head in listOf("Entrée :", "Plat :", "Dessert :")) assertEquals(emptyList<String>(), rows[head])
        assertEquals(listOf("15,1€"), rows["MENU SUGGESTION ()"]) // the set menu's price is its heading's, not the starter's
    }

    @Test fun aLineKeptAsPrintedUnderASlantedOneKeepsItsRowAndPrice() {
        val rows = list(listOf(wine, cup, cupPrice, bottle, bottlePrice), asPrinted = cup)
        assertEquals(listOf("6,00 €"), rows["La coupe 10 cl"])
        assertEquals(listOf("32,00 €"), rows["La bouteille 75 cl"])
    }

    @Test fun aPriceWhoseDrinkWasNotReadStandsAlone() {
        val rows = list(listOf(wine, cupPrice, bottle, bottlePrice))
        assertEquals(listOf("32,00 €"), rows["La bouteille 75 cl"])
        assertEquals(listOf("6,00 €"), rows[""])
        assertEquals(emptyList<String>(), rows[wine.original])
    }

    @Test fun twoColumnsOfPricesStayTogetherAndColumnHeadsTakeNone() {
        val rows = list(
            listOf(
                print("EAUX MINERALES", 240f, 440f, 417f, 433f), print("100cl", 477f, 447f, 513f, 446f), print("50cl", 533f, 446f, 561f, 445f),
                print("Vittel", 142f, 483f, 177f, 483f), print("4,80", 490f, 465f, 518f, 464f), print("3,00", 542f, 464f, 569f, 463f),
                print("San Pellegrino", 141f, 501f, 233f, 497f), print("4,80", 491f, 484f, 519f, 483f), print("3,00", 543f, 482f, 571f, 481f),
                print("ALCOOLS ET LIQUEURS (3 cl)", 182f, 575f, 478f, 563f),
                print("Mirabelle", 135f, 613f, 198f, 610f), print("3,90", 548f, 600f, 578f, 598f),
                print("Poire", 135f, 632f, 169f, 632f), print("3,90", 549f, 620f, 579f, 619f),
                print("Bénédictine", 134f, 653f, 213f, 651f), print("3,90", 550f, 640f, 580f, 639f),
                print("Cognac Chartier VSOP", 133f, 672f, 280f, 668f), print("3,90", 551f, 661f, 581f, 660f),
                print("Rhum", 128f, 773f, 167f, 773f), print("3,90", 557f, 765f, 587f, 764f),
                print("Get 27", 124f, 793f, 168f, 792f), print("4cl....................", 340f, 790f, 533f, 791f), print("3,90", 558f, 787f, 588f, 785f),
            ),
        )
        assertEquals(listOf("4,80", "3,00"), rows["Vittel"])
        assertEquals(listOf("4,80", "3,00"), rows["San Pellegrino"])
        for (name in listOf("Mirabelle", "Poire", "Bénédictine", "Cognac Chartier VSOP", "Rhum")) assertEquals(name, listOf("3,90"), rows[name])
        for (head in listOf("EAUX MINERALES", "100cl", "50cl")) assertEquals(head, emptyList<String>(), rows[head].orEmpty())
        assertEquals(listOf("27"), rows["Get 27"]) // the figure in the drink's name is not the rum's price
        assertEquals(listOf("3,90"), rows["4cl"]) // the line that drink's price stands on
    }
}
