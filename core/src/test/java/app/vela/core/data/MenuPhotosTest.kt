package app.vela.core.data

import app.vela.core.model.Photo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MenuPhotosTest {
    private fun visible(
        resolving: Boolean = false, food: Boolean = true, photos: Boolean = false,
        url: Boolean = false, sections: Boolean = false, categories: Boolean = false,
        viewing: Boolean = false, held: Boolean = false, load: Boolean = true,
    ) = MenuPhotos.shouldShowMenuTab(
        resolving = resolving, photosHeld = held, loadPhotos = load, isFoodPlace = food,
        hasMenuPhotos = photos, hasMenuUrl = url, hasMenuSections = sections,
        canLoadCategories = categories, currentlyOnMenu = viewing,
    )

    @Test
    fun `food places show Menu tab when categories can load on tap`() {
        assertTrue(visible(categories = true))
        assertFalse(visible(food = false, categories = true))
        assertFalse(visible(resolving = true, photos = true, url = true, categories = true))
    }

    @Test
    fun `Menu tab stays visible while viewing or when a link or structured menu exists`() {
        assertTrue(visible(viewing = true))
        assertTrue(visible(url = true, held = true, load = false))
        assertTrue(visible(sections = true, held = true, load = false))
    }

    @Test
    fun `duplicate images keep the newest URL while filling missing metadata`() {
        val merged = MenuPhotos.mergeCategorized(
            existingUrls = listOf("img=w100", "img=w200"),
            existingDates = listOf("May", "April"), existingCategories = emptyList(),
            incoming = listOf(Photo("img=w300", category = "Menu"), Photo("img=w400")),
            incomingDates = emptyList(),
        )
        assertEquals(listOf("img=w400"), merged.urls)
        assertEquals(listOf("May"), merged.dates)
        assertEquals(listOf("Menu"), merged.categories)
    }

    @Test
    fun `merging a smaller categorized batch preserves existing RPC photos and dates`() {
        val existingUrls = listOf(
            "https://lh3.googleusercontent.com/p/IMG1=w1024-h768",
            "https://lh3.googleusercontent.com/p/IMG2=w1024-h768",
            "https://lh3.googleusercontent.com/p/IMG3=w1024-h768",
        )
        val existingDates = listOf("May 2026", "April 2026", null)
        val existingCats = listOf<String?>(null, null, null)

        val incoming = listOf(
            Photo("https://lh3.googleusercontent.com/p/IMG1=w600-h450", category = "Menu"),
            Photo("https://lh3.googleusercontent.com/p/IMG4=w600-h450", category = "Menu"),
        )
        val merged = MenuPhotos.mergeCategorized(
            existingUrls = existingUrls,
            existingDates = existingDates,
            existingCategories = existingCats,
            incoming = incoming,
            incomingDates = listOf(null, "June 2026"),
        )

        assertEquals(4, merged.urls.size)
        assertEquals(listOf("Menu", "Menu", null, null), merged.categories)
        assertEquals(listOf("May 2026", "June 2026", "April 2026", null), merged.dates)
    }

    @Test
    fun `builds search menu query with locality when missing from name`() {
        assertEquals("Aposto Karlsruhe menu", MenuPhotos.buildSearchMenuQuery("Aposto Karlsruhe", "Waldstr. 57, 76133 Karlsruhe, Germany"))
        assertEquals(
            "OrientTal Shisha Bar - Karlsruhe menu",
            MenuPhotos.buildSearchMenuQuery("OrientTal Shisha Bar - Karlsruhe", "Passagehof 22, 76133 Karlsruhe-Innenstadt-West, Germany"),
        )
        assertEquals("Min Ramen Bar Karlsruhe menu", MenuPhotos.buildSearchMenuQuery("Min Ramen Bar", "Waldstr. 19, 76133 Karlsruhe, Germany"))
        assertEquals("Cafe Baden-Baden menu", MenuPhotos.buildSearchMenuQuery("Cafe", "Lange Str. 1, 76530 Baden-Baden, Germany"))
        assertEquals("Neptune Oyster Boston menu", MenuPhotos.buildSearchMenuQuery("Neptune Oyster", "63 Salem St, Boston, MA 02113, USA"))
        assertEquals("Cafe menu", MenuPhotos.buildSearchMenuQuery("Cafe", null))
    }

    @Test
    fun `splits descriptive section headings while keeping short hyphenated titles intact`() {
        val (t1, s1) = MenuPhotos.splitSectionHeading("PIZZA NORMAL | 32CM  - Alle Pizzen sind mit unserem High-Protein-Teig erhältlich.")
        assertEquals("PIZZA NORMAL | 32CM", t1)
        assertEquals("Alle Pizzen sind mit unserem High-Protein-Teig erhältlich.", s1)

        val (t2, s2) = MenuPhotos.splitSectionHeading("PIZZA PICCOLA")
        assertEquals("PIZZA PICCOLA", t2)
        assertEquals(null, s2)

        val (t3, s3) = MenuPhotos.splitSectionHeading("Coca - Cola")
        assertEquals("Coca - Cola", t3)
        assertEquals(null, s3)
    }

    @Test
    fun `parses structured menu payload with highlights, pages, provider, and sections`() {
        val payload = """
            {
              "menuUrl": "https://www.aposto.eu/restaurants/karlsruhe/karte",
              "provider": "Provided by\u00A0Uber Eats",
              "menuPages": [
                "https://lh3.googleusercontent.com/grass-cs/PAGE1=w200-h200",
                "https://evil.example/not-google.jpg"
              ],
              "highlights": [
                {"name": "Pizza Aposto", "popular": true, "img": "https://lh3.googleusercontent.com/grass-cs/DISH1=w160-h160"},
                {"name": "Lasagne Al Forno", "popular": false, "img": "https://lh3.googleusercontent.com/grass-cs/DISH2=w160-h160"},
                {"name": "Bad", "popular": false, "img": "data:image/gif;base64,R0lGOD"}
              ],
              "sections": [
                {
                  "title": "PIZZA NORMAL | 32CM - Alle Pizzen sind mit unserem High-Protein-Teig erhältlich.",
                  "items": [
                    {
                      "leaves": ["DOLCE PICCANTE (Scharf)", "€13.90", "Scharfe Salami | Chili-Honig"],
                      "img": "https://lh3.googleusercontent.com/food/ITEM1=w120-h120"
                    },
                    {
                      "leaves": ["Tamago", "1,00 €", "(Ei)", "Popular"],
                      "img": ""
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        val parsed = MenuPhotos.parseSearchMenuPayload(payload)
        assertEquals("https://www.aposto.eu/restaurants/karlsruhe/karte", parsed.menuUrl)
        assertEquals("Provided by Uber Eats", parsed.provider)
        assertEquals(1, parsed.menuPages.size)
        assertTrue(parsed.menuPages[0].url.endsWith("=w1024-h768"))
        assertEquals(2, parsed.highlights.size)
        assertEquals("Pizza Aposto", parsed.highlights[0].dishName)
        assertTrue(parsed.highlights[0].popular)
        assertEquals("Lasagne Al Forno", parsed.highlights[1].dishName)
        assertFalse(parsed.highlights[1].popular)
        assertEquals(1, parsed.sections.size)
        assertEquals("PIZZA NORMAL | 32CM", parsed.sections[0].title)
        assertEquals("Alle Pizzen sind mit unserem High-Protein-Teig erhältlich.", parsed.sections[0].subtitle)
        assertEquals(2, parsed.sections[0].items.size)
        val first = parsed.sections[0].items[0]
        assertEquals("DOLCE PICCANTE (Scharf)", first.name)
        assertEquals("€13.90", first.price)
        assertEquals("Scharfe Salami | Chili-Honig", first.description)
        assertEquals("https://lh3.googleusercontent.com/food/ITEM1=w300-h300-k-no", first.photoUrl)
        val second = parsed.sections[0].items[1]
        assertEquals("Tamago", second.name)
        assertEquals("1,00 €", second.price)
        assertEquals("(Ei)", second.description)
        assertTrue(second.popular)
        assertEquals(null, second.photoUrl)
    }

    @Test
    fun `merging highlights preserves named popular metadata over unnamed visitor photos`() {
        val unnamed = listOf(
            Photo("https://lh3.googleusercontent.com/grass-cs/DISH1=w1024-h768", postedText = "May 2026"),
            Photo("https://lh3.googleusercontent.com/grass-cs/VISITOR=w1024-h768", postedText = "April 2026"),
        )
        val named = listOf(
            Photo("https://lh3.googleusercontent.com/grass-cs/DISH1=w600-h750-k-no", dishName = "Pizza Aposto", popular = true),
            Photo("https://lh3.googleusercontent.com/grass-cs/DISH2=w600-h750-k-no", dishName = "Lasagne Al Forno"),
        )
        val merged = MenuPhotos.mergeDishes(unnamed, named)
        assertEquals(3, merged.size)
        assertEquals("Pizza Aposto", merged[0].dishName)
        assertTrue(merged[0].popular)
        assertEquals("May 2026", merged[0].postedText)
        assertEquals("Lasagne Al Forno", merged[1].dishName)
        assertEquals(null, merged[2].dishName)
    }
}
