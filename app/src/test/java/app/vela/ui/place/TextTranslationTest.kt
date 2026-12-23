package app.vela.ui.place

import app.vela.core.model.MenuItem
import app.vela.core.model.MenuSection
import app.vela.core.phototext.TranslatedLines
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TextTranslationTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `policy translates Title Case menu headings and dish names while skipping prices and URLs`() {
        assertTrue(MenuTranslatePolicy.translatable("Menus gastronomiques"))
        assertTrue(MenuTranslatePolicy.translatable("Entrees Chaudes"))
        assertTrue(MenuTranslatePolicy.translatable("Menu en 6 services"))
        assertTrue(MenuTranslatePolicy.translatable("Menu vegetal en 8 services"))
        assertTrue(MenuTranslatePolicy.translatable("ラーメン"))
        assertFalse(MenuTranslatePolicy.translatable("€360.00"))
        assertFalse(MenuTranslatePolicy.translatable("$14.50"))
        assertFalse(MenuTranslatePolicy.translatable("13h00"))
        assertFalse(MenuTranslatePolicy.translatable("https://example.com/menu"))
        assertFalse(MenuTranslatePolicy.translatable("a"))
    }

    @Test fun `policy detects foreign menus across French, Spanish, German, Italian, and non-Latin scripts`() {
        // French prose + section menu
        assertTrue(
            MenuTranslatePolicy.looksForeign(
                listOf(
                    "Menus gastronomiques",
                    "Menu en 6 services",
                    "Afin de vous assurer une expérience de qualité, nous vous informons que le menu en six services doit être commandés au plus tard à 13h00 pour le service du déjeuner.",
                ),
            ),
        )
        // Short dish-only French menu with no prose sentences
        assertTrue(
            MenuTranslatePolicy.looksForeign(
                listOf("Entrées", "Soupe à l'oignon", "Crème brûlée", "Tarte aux pommes"),
            ),
        )
        // Short Japanese menu
        assertTrue(MenuTranslatePolicy.looksForeign(listOf("ラーメン", "餃子", "炒飯")))
        // Short German menu
        assertTrue(MenuTranslatePolicy.looksForeign(listOf("Vorspeisen", "Hauptgerichte", "Schnitzel mit Pommes")))
        // Short Spanish menu
        assertTrue(MenuTranslatePolicy.looksForeign(listOf("Entrantes", "Pollo al limón", "Postres")))
    }

    @Test fun `policy does not flag English menus with an occasional borrowed dish name`() {
        assertFalse(
            MenuTranslatePolicy.looksForeign(
                listOf(
                    "Appetizers",
                    "Grilled Chicken Caesar Salad",
                    "Crisp romaine lettuce with parmesan cheese and garlic croutons",
                    "Classic Cheeseburger",
                    "Served with French fries and coleslaw",
                    "Crème Brûlée",
                    "Soft Drinks",
                ),
            ),
        )
        assertFalse(MenuTranslatePolicy.looksForeign(listOf("Burgers", "Fries", "Milkshakes")))
    }

    @Test fun `for another reader only the script decides`() {
        assertFalse(MenuTranslatePolicy.looksForeign(listOf("Vorspeisen", "Hauptgerichte", "Schnitzel mit Pommes"), "de"))
        assertTrue(MenuTranslatePolicy.looksForeign(listOf("ラーメン定食の案内", "焼き餃子のセット"), "de"))
    }

    private val replies = mapOf("Entrées" to "Starters", "Soupe à l'oignon" to "Onion soup", "Tarte aux pommes" to "Apple tart")
    private var calls = 0
    private fun engine() = PageEngine(
        listOf(LineEngine("fake", 2000, 40) { joined -> calls++; joined.split('\n').joinToString("\n") { replies[it] ?: it } }), concurrency = 1,
    )

    @Test fun `a menu is translated in one batch and the original comes back`() = runBlocking {
        val tt = TextTranslation(this, replies.keys.toList(), "en", menu = true, newEngine = { engine() }, kept = null)
        assertTrue(tt.foreign)
        assertEquals("Soupe à l'oignon", tt.show("Soupe à l'oignon"))
        tt.translate(); tt.awaitDone()
        assertEquals("Onion soup", tt.show("Soupe à l'oignon"))
        assertEquals("Onion soup", tt.menu(listOf(MenuSection("Entrées", listOf(MenuItem("Soupe à l'oignon"))))).single().items.single().name)
        assertEquals(1, calls)
        tt.toggle()
        assertEquals("Soupe à l'oignon", tt.show("Soupe à l'oignon"))
        tt.toggle(); tt.awaitDone()
        assertEquals("Onion soup", tt.show("Soupe à l'oignon"))
        assertEquals(1, calls)
    }

    @Test fun `a translated line is kept and not asked again`() = runBlocking {
        val f = File(tmp.root, "lines.json")
        TextTranslation(this, replies.keys.toList(), "en", menu = true, newEngine = { engine() }, kept = TranslatedLines(f)).run { translate(); awaitDone() }
        val again = TextTranslation(this, replies.keys.toList(), "en", menu = true, newEngine = { engine() }, kept = TranslatedLines(f))
        again.translate(); again.awaitDone()
        assertEquals("Apple tart", again.show("Tarte aux pommes"))
        assertEquals(1, calls)
        assertFalse(f.readText().contains("pommes"))
    }

    @Test fun `when no engine answers it says so`() = runBlocking {
        val tt = TextTranslation(this, replies.keys.toList(), "en", menu = true, newEngine = { null }, kept = null)
        tt.translate(); tt.awaitDone()
        assertTrue(tt.failed)
        assertFalse(tt.on)
    }

    @Test fun `a long menu is read in one pass over its first part`() {
        assertEquals(listOf("cr\u00e8me", "br\u00fbl\u00e9e", "x", "tarte"), PageTranslatePolicy.letterRuns("cr\u00e8me br\u00fbl\u00e9e x2, (tarte)"))
        assertEquals(emptyList<String>(), PageTranslatePolicy.letterRuns("12 / 3"))
        val long = List(3000) { "Grilled chicken with fresh cheese and garlic sauce" }
        assertTrue(MenuTranslatePolicy.sampleOf(long).length in 12_000..12_100)
        assertFalse(MenuTranslatePolicy.looksForeign(long))
        assertTrue(MenuTranslatePolicy.looksForeign(List(3000) { "Hauptgerichte mit Beilagen und Schnitzel" }))
    }
}
