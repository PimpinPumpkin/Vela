package app.vela.core.i18n

import app.vela.core.model.Lane
import app.vela.core.model.LaneSide
import app.vela.core.model.laneGuidance
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class NavStringsTest {

    // The registry is process-global — never leave it non-English for the other (English-asserting) nav tests.
    @After fun resetToEnglish() = NavStringsRegistry.setLocale(Locale.ENGLISH)

    @Test fun `english phrases match the original osrmPhrase templates`() {
        val en = EnNavStrings
        assertEquals("Turn right onto the local street", en.phrase("turn", "right", "the local street", null, null, null))
        assertEquals("Continue onto I 80", en.phrase("continue", "straight", "I 80", null, null, null))
        assertEquals("Take exit 15 toward Sacramento", en.phrase("off ramp", null, null, "Sacramento", "15", null))
        assertEquals("At the roundabout, take the 2nd exit onto Elm St", en.phrase("roundabout", null, "Elm St", null, null, 2))
        // The spoken "take exit N" -> "take the N exit" rewrite (an espeak workaround for motorway
        // exits) must not touch the roundabout ordinal: it read "take the 2 exit" (user 2026-09-05).
        assertEquals("At the roundabout, take the 2nd exit onto Elm Street", en.expandForSpeech("At the roundabout, take the 2nd exit onto Elm St"))
        assertEquals("Make a U-turn onto Main St", en.phrase("uturn", null, "Main St", null, null, null))
        assertEquals("Head out on F St", en.phrase("depart", null, "F St", null, null, null))
        assertEquals("Arrive at your destination", en.phrase("arrive", null, null, null, null, null))
    }

    @Test fun `french reorders the modifier and keeps the road name untranslated`() {
        val fr = FrNavStrings
        assertEquals("Tournez à gauche sur Rue de Rivoli", fr.phrase("turn", "left", "Rue de Rivoli", null, null, null))
        assertEquals("Prenez la sortie 15 vers Sacramento", fr.phrase("off ramp", null, null, "Sacramento", "15", null))
        assertEquals("Au rond-point, prenez la 2e sortie sur Elm St", fr.phrase("roundabout", null, "Elm St", null, null, 2))
        assertEquals("Faites demi-tour sur Main St", fr.phrase("uturn", null, "Main St", null, null, null))
        assertEquals("Vous êtes arrivé à destination", fr.phrase("arrive", null, null, null, null, null))
        // The road NAME ("Rue de Rivoli") is data — never translated.
        assertEquals("Continuez sur Rue de Rivoli", fr.phrase("continue", "straight", "Rue de Rivoli", null, null, null))
    }

    @Test fun `registry defaults to english and switches by language`() {
        assertEquals(EnNavStrings, NavStringsRegistry.current()) // default, locale-independent
        assertEquals(FrNavStrings, NavStringsRegistry.forLanguage("fr"))
        assertEquals(JaNavStrings, NavStringsRegistry.forLanguage("ja")) // now translated
        assertEquals(EnNavStrings, NavStringsRegistry.forLanguage("ko")) // untranslated → English fallback
        // Portuguese splits by country: Portugal's table for pt and pt-PT, Brazil's for pt-BR (PR #825).
        assertEquals("pt", NavStringsRegistry.tagOf(java.util.Locale("pt")))
        assertEquals("pt", NavStringsRegistry.tagOf(java.util.Locale("pt", "PT")))
        assertEquals("pt-br", NavStringsRegistry.tagOf(java.util.Locale("pt", "BR")))
        assertEquals(PtPtNavStrings, NavStringsRegistry.forLanguage("pt"))
        assertEquals(PtPtNavStrings, NavStringsRegistry.forLanguage("pt-PT"))
        assertEquals(PtBrNavStrings, NavStringsRegistry.forLanguage("pt-br"))
        assertEquals("Vire à esquerda na Rua Augusta", PtPtNavStrings.phrase("turn", "left", "Rua Augusta", null, null, null))
        assertEquals("1 quilómetro", PtPtNavStrings.spokenDistance(1000.0, imperial = false))
        NavStringsRegistry.setLocale(Locale.FRANCE)
        assertEquals(FrNavStrings, NavStringsRegistry.current())
        NavStringsRegistry.setLocale(Locale.US) // reset so other tests see English
        assertEquals(EnNavStrings, NavStringsRegistry.current())
    }

    @Test fun `spoken distance is unit-aware and localized`() {
        assertEquals("500 feet", EnNavStrings.spokenDistance(152.4, true))
        // 820, 920, 1,000 and 1,120 feet are short of a quarter mile; 1,180 rounds to it.
        assertEquals("800 feet", EnNavStrings.spokenDistance(250.0, true))
        assertEquals("900 feet", EnNavStrings.spokenDistance(280.0, true))
        assertEquals("1000 feet", EnNavStrings.spokenDistance(305.0, true))
        assertEquals("1000 feet", EnNavStrings.spokenDistance(341.0, true))
        assertEquals("a quarter mile", EnNavStrings.spokenDistance(360.0, true))
        assertEquals("150 meters", EnNavStrings.spokenDistance(150.0, false))
        assertEquals("500 pieds", FrNavStrings.spokenDistance(152.4, true))
        assertEquals("150 mètres", FrNavStrings.spokenDistance(150.0, false))
    }

    @Test fun `the frame and arrival are localized`() {
        assertEquals("In 500 feet, turn right", EnNavStrings.inThen("500 feet", "Turn right"))
        assertEquals("Dans 150 mètres, Tournez à droite", FrNavStrings.inThen("150 mètres", "Tournez à droite"))
        // EN carries a trailing semicolon ON PURPOSE — spoken-only string; the punctuation shapes the
        // Piper voice's final prosody contour (user A/B'd: semicolon > period > bare). See EnNavStrings.
        assertEquals("You have arrived;", EnNavStrings.arrived())
        assertEquals("Vous êtes arrivé", FrNavStrings.arrived())
    }

    @Test fun `session lines are localized`() {
        assertEquals("Head east on F St", EnNavStrings.startNav("Head east on F St"))
        assertEquals("Starting navigation", EnNavStrings.startNav(""))
        // A first step close by: English opens on that step's own line, as Google does.
        assertEquals(null, EnNavStrings.openerNearStep("Head east on F St"))
        assertEquals(FrNavStrings.startNav("Prenez F St"), FrNavStrings.openerNearStep("Prenez F St"))
        assertEquals("Démarrage de la navigation. Prenez F St", FrNavStrings.startNav("Prenez F St"))
        assertEquals("You've reached Costco", EnNavStrings.reachedStop("Costco"))
        assertEquals("You've reached your stop", EnNavStrings.reachedStop(""))
        assertEquals("Vous êtes arrivé à Costco", FrNavStrings.reachedStop("Costco"))
        assertEquals("Vous êtes arrivé à votre étape", FrNavStrings.reachedStop(""))
        assertEquals("Taking the faster route. Turn right", EnNavStrings.fasterRoute("Turn right"))
        assertEquals("Itinéraire plus rapide. Tournez à droite", FrNavStrings.fasterRoute("Tournez à droite"))
    }

    @Test fun `lane guidance derives side + count and speaks it`() {
        // 3 lanes, right 2 valid → "Use the right 2 lanes"
        val right2 = listOf(Lane(listOf("straight"), false), Lane(listOf("right"), true), Lane(listOf("right"), true))
        val g = laneGuidance(right2)!!
        assertEquals(LaneSide.RIGHT, g.side)
        assertEquals(2, g.count)
        assertEquals("Use the right 2 lanes", EnNavStrings.useLanes(g.side, g.count))
        assertEquals("Empruntez les 2 voies de droite", FrNavStrings.useLanes(g.side, g.count))
        // single left lane
        val left1 = laneGuidance(listOf(Lane(listOf("left"), true), Lane(listOf("straight"), false)))!!
        assertEquals(LaneSide.LEFT, left1.side)
        assertEquals(1, left1.count)
        assertEquals("Use the left lane", EnNavStrings.useLanes(left1.side, left1.count))
        assertEquals("Empruntez la voie de gauche", FrNavStrings.useLanes(left1.side, left1.count))
        // Lane guidance PREFACES the maneuver (Google-style), not appended after it.
        assertEquals(
            "Use the right 2 lanes to take exit 172 toward Sacramento",
            EnNavStrings.useLanesToDo(g.side, g.count, "Take exit 172 toward Sacramento"),
        )
        // A ramp on the side the lanes name does not say the side twice.
        assertEquals(
            "Use the right 2 lanes to take the ramp toward CA 99 North",
            EnNavStrings.useLanesToDo(g.side, g.count, "Take the ramp on the right toward CA 99 North"),
        )
        // Other languages fall back to a safe two-sentence, lanes-first form.
        assertEquals(
            "Empruntez les 2 voies de droite. Prenez la sortie 172",
            FrNavStrings.useLanesToDo(g.side, g.count, "Prenez la sortie 172"),
        )
        // nothing useful: all valid, non-contiguous, or too few lanes → null
        assertEquals(null, laneGuidance(listOf(Lane(listOf("s"), true), Lane(listOf("s"), true))))
        assertEquals(null, laneGuidance(listOf(Lane(listOf("l"), true), Lane(listOf("s"), false), Lane(listOf("r"), true))))
        assertEquals(null, laneGuidance(listOf(Lane(listOf("s"), true))))
    }

    @Test fun `expandForSpeech is English-only opt-in`() {
        assertEquals("Turn right onto Main Street", EnNavStrings.expandForSpeech("Turn right onto Main St"))
        assertEquals("one twenty eighth Street", EnNavStrings.expandForSpeech("128th St"))
        // Google's exit signs.
        assertEquals("take the one forty seven exit, toward Bush Intercontinental Airport, Denver International Airport",
            EnNavStrings.expandForSpeech("Take exit 147 toward Bush Intercont'l Arpt, Denver Int'l Airport"))
        // French leaves the text — including a road abbreviation — untouched (interface default identity).
        assertEquals("Tournez sur Rue St", FrNavStrings.expandForSpeech("Tournez sur Rue St"))
        // Other languages also leave text untouched (they use the interface default).
        assertEquals("Biegen Sie ab auf Hauptstr", DeNavStrings.expandForSpeech("Biegen Sie ab auf Hauptstr"))
    }

    @Test fun `a comma breaks the maneuver off the sign destination so espeak keeps take`() {
        // "take the ramp toward Woodland" mis-voweled "take" -> the comma isolates the verb clause.
        assertEquals("Take the ramp, toward Woodland", EnNavStrings.expandForSpeech("Take the ramp toward Woodland"))
        // "take exit" itself mis-vowels too ("tacake") - spoken as "take the N exit" (2026-07-16).
        assertEquals("take the 15 exit, toward Sacramento", EnNavStrings.expandForSpeech("Take exit 15 toward Sacramento"))
        // Plain turns use "onto", not "toward", so they are untouched (no stray comma).
        assertEquals("Turn right onto Main Street", EnNavStrings.expandForSpeech("Turn right onto Main St"))
    }

    @Test fun `route refs are spoken the way drivers say them`() {
        val en = EnNavStrings
        // An Interstate is the stressed letter I, written "eye" for the voice, with a space or a
        // hyphen in the ref.
        assertEquals("Continue on eye two eighty South for 4 miles", en.expandForSpeech("Continue on I 280 South for 4 miles"))
        assertEquals("Merge onto eye five oh five North", en.expandForSpeech("Merge onto I-505 North"))
        assertEquals("Keep left to stay on eye six eighty North", en.expandForSpeech("Keep left to stay on I 680 N"))
        assertEquals("Continue on eye 80 East for 9 miles", en.expandForSpeech("Continue on I 80 East for 9 miles"))
        // After "toward" it is the same, said in one breath with the clause before it: no comma
        // before "toward", where the voice ran "toward I" together and the I was lost.
        assertEquals("In half a mile, use the right 3 lanes to take the 72 exit toward eye 80",
            en.expandForSpeech("In half a mile, use the right 3 lanes to take exit 72 toward I 80"))
        assertEquals("Take the ramp toward eye 5 North", en.expandForSpeech("Take the ramp toward I-5 N"))
        assertEquals("Keep right toward eye two eighty South", en.expandForSpeech("Keep right toward I 280 South"))
        assertEquals("Keep left toward eye 80 East: Sacramento", en.expandForSpeech("Keep left toward I-80 E: Sacramento"))
        // A town after "toward" keeps the comma, and so does an Interstate later in the sign.
        assertEquals("take the 4A exit, toward Davis, eye 80 West", en.expandForSpeech("Take exit 4A toward Davis, I 80 W"))
        // US routes and state routes, with a space or a hyphen.
        assertEquals("Keep left to stay on US one oh one North", en.expandForSpeech("Keep left to stay on US 101 North"))
        assertEquals("Merge onto US 50 East", en.expandForSpeech("Merge onto US-50 E"))
        assertEquals("Take the ramp on the right, toward State Route one thirteen North",
            en.expandForSpeech("Take the ramp on the right toward CA 113 North"))
        assertEquals("take the 72 exit, toward State Route 99 South", en.expandForSpeech("Take exit 72 toward CA-99 S"))
        assertEquals("Merge onto State Route 99", en.expandForSpeech("Merge onto SR 99"))
        assertEquals("Turn left onto State Route one thirteen", en.expandForSpeech("Turn left onto State Route 113"))
        assertEquals("Turn right onto Highway one oh one", en.expandForSpeech("Turn right onto Hwy 101"))
    }

    @Test fun `the dial puts back I and Interstate after toward`() {
        app.vela.core.config.TuneOverride.reader = { if (it == "interstateEye") 0.0 else null }
        try {
            assertEquals("Take the ramp, toward Interstate 5 North", EnNavStrings.expandForSpeech("Take the ramp toward I-5 N"))
            assertEquals("Continue on I two eighty South for 4 miles", EnNavStrings.expandForSpeech("Continue on I 280 South for 4 miles"))
        } finally {
            app.vela.core.config.TuneOverride.reader = null
        }
    }

    @Test fun `numbers that are not route numbers keep their reading`() {
        val en = EnNavStrings
        assertEquals("In 500 feet, take the 12 exit", en.expandForSpeech("In 500 feet, take exit 12"))
        assertEquals("Use the right 3 lanes to take the 4A exit, toward Davis",
            en.expandForSpeech("Use the right 3 lanes to take exit 4A toward Davis"))
        // A house number and a ZIP code: "CA 95616" is not a state route.
        assertEquals("You've reached 1451 West Covell Boulevard, Davis, CA 95616",
            en.expandForSpeech("You've reached 1451 W Covell Blvd, Davis, CA 95616"))
        assertEquals("Turn left onto one twenty eighth Street", en.expandForSpeech("Turn left onto 128th St"))
        assertEquals("You arrive around five forty nine PM", en.expandForSpeech("You arrive around 5:49 PM"))
        assertEquals("Continue for 280 miles", en.expandForSpeech("Continue for 280 miles"))
    }

    @Test fun `a three or four digit exit number is said in pairs`() {
        val en = EnNavStrings
        assertEquals("In 500 feet, take the one eighty six exit", en.expandForSpeech("In 500 feet, take exit 186"))
        assertEquals("Use the right 3 lanes to take the five 19B exit, toward J Street",
            en.expandForSpeech("Use the right 3 lanes to take exit 519B toward J Street"))
        assertEquals("take the one hundred exit, toward Davis", en.expandForSpeech("Take exit 100 toward Davis"))
        assertEquals("take the eleven oh five exit", en.expandForSpeech("Take exit 1105"))
        assertEquals("Exit two eighty, toward Davis", en.expandForSpeech("Exit 280 toward Davis"))
        assertEquals("take the 72B exit", en.expandForSpeech("Take exit 72B"))
    }

    @Test fun `a lettered street, an initialism and a transit line keep their letter`() {
        val en = EnNavStrings
        assertEquals("Turn right onto E Street", en.expandForSpeech("Turn right onto E Street"))
        assertEquals("Turn left onto N Street Northwest", en.expandForSpeech("Turn left onto N St NW"))
        assertEquals("Turn right onto J Street", en.expandForSpeech("Turn right onto J St"))
        assertEquals("Head to U.S. Route 50", en.expandForSpeech("Head to U.S. Route 50"))
        assertEquals("You've reached S&P Deli", en.expandForSpeech("You've reached S&P Deli"))
        assertEquals("You've reached Anna W. Smith Dental", en.expandForSpeech("You've reached Anna W. Smith Dental"))
        assertEquals("Take N towards Ocean Beach from Church Street & Duboce Avenue",
            en.expandForSpeech("Take N towards Ocean Beach from Church St & Duboce Ave"))
        // A compass letter before a name, or after a road, is still the direction.
        assertEquals("Turn left onto North Main Street", en.expandForSpeech("Turn left onto N Main St"))
        assertEquals("Turn right onto 5th Avenue South", en.expandForSpeech("Turn right onto 5th Ave S"))
        assertEquals("Get off at West Capitol Avenue", en.expandForSpeech("Get off at W. Capitol Ave"))
    }

    @Test fun `St and Dr at the start of a name are Saint and Doctor`() {
        val en = EnNavStrings
        assertEquals("Turn right onto Saint Johns Road", en.expandForSpeech("Turn right onto St Johns Rd"))
        assertEquals("Turn left onto Doctor Martin Luther King Junior Boulevard",
            en.expandForSpeech("Turn left onto Dr Martin Luther King Jr Blvd"))
        assertEquals("Turn right onto Doctor Martin Luther King Junior Way",
            en.expandForSpeech("Turn right onto Dr. Martin Luther King Jr. Way"))
        assertEquals("Take the ramp, toward Saint Helena", en.expandForSpeech("Take the ramp toward St. Helena"))
        assertEquals("Saint Johns Road will be on your right", en.expandForSpeech("St Johns Rd will be on your right"))
        // After a name's own word they are the road type.
        assertEquals("Turn left onto Elm Drive", en.expandForSpeech("Turn left onto Elm Dr"))
        assertEquals("Turn left onto 5th Street Northwest", en.expandForSpeech("Turn left onto 5th St NW"))
        // "Ct" is a court only as written: "CT" is not.
        assertEquals("Turn right onto Oak Court", en.expandForSpeech("Turn right onto Oak Ct"))
        assertEquals("You've reached CT Imaging", en.expandForSpeech("You've reached CT Imaging"))
    }

    @Test fun `an english lane line before a roundabout keeps the roundabout in front`() {
        assertEquals("At the roundabout, use the left lane to take the 2nd exit onto Elm Street",
            EnNavStrings.useLanesToDo(LaneSide.LEFT, 1, "At the roundabout, take the 2nd exit onto Elm Street"))
        assertEquals("Use the right 2 lanes to take exit 52 toward Davis",
            EnNavStrings.useLanesToDo(LaneSide.RIGHT, 2, "Take exit 52 toward Davis"))
    }

    @Test fun `german says one kilometer in the dative and puts the verb first after dann`() {
        val de = DeNavStrings
        val turn = de.phrase("turn", "left", "Elm St", null, null, null)
        assertEquals("In einem Kilometer, $turn", de.inThen(de.spokenDistance(1000.0, false), turn))
        assertEquals("einer Meile", de.spokenDistance(1609.34, true))
        assertEquals("1,5 Kilometern", de.spokenDistance(1500.0, false))
        assertEquals("$turn, dann liegt Ihr Ziel rechts", de.thenAfter(turn, de.destinationWillBe(false)))
        assertEquals("$turn, dann liegt Ihr Ziel voraus", de.thenNext(turn, de.destinationWillBe(null)))
        // A turn starts with its verb already.
        assertEquals("$turn, dann biegen Sie rechts ab", de.thenNext(turn, "Biegen Sie rechts ab"))
    }

    @Test fun `persian distances are rounded as the other languages round them`() {
        val fa = FaNavStrings
        assertEquals("۴۰۰ فوت", fa.spokenDistance(122.0, true))
        assertEquals("۰.۲ مایل", fa.spokenDistance(400.0, true))
        assertEquals("۴۴۰ متر", fa.spokenDistance(437.0, false))
        assertEquals("۱.۵ کیلومتر", fa.spokenDistance(1500.0, false))
    }

    @Test fun `hungarian takes az before a number only when it is said with a vowel`() {
        val hu = HuNavStrings
        fun exit(n: String) = hu.phrase("off ramp", null, null, null, n, null)
        assertEquals("Hajts ki a 13 kijáratnál", exit("13"))
        assertEquals("Hajts ki a 11 kijáratnál", exit("11"))
        assertEquals("Hajts ki a 186 kijáratnál", exit("186"))
        assertEquals("Hajts ki az 1A kijáratnál", exit("1A"))
        assertEquals("Hajts ki az 52 kijáratnál", exit("52"))
        assertEquals("Hajts ki az 1105 kijáratnál", exit("1105"))
        assertEquals("A körforgalomnál hajts ki az 1. kijáratnál", hu.phrase("roundabout", null, null, null, null, 1))
        assertEquals("A körforgalomnál hajts ki a 2. kijáratnál", hu.phrase("roundabout", null, null, null, null, 2))
    }

    @Test fun `other languages keep the written ref`() {
        assertEquals("Prenez la sortie 72 vers I 280", FrNavStrings.expandForSpeech("Prenez la sortie 72 vers I 280"))
        assertEquals("Fahren Sie weiter auf US 101", DeNavStrings.expandForSpeech("Fahren Sie weiter auf US 101"))
    }

    @Test fun `chinese and japanese phrases plus the zh script split in the registry`() {
        assertEquals(ZhNavStrings, NavStringsRegistry.forLanguage("zh"))
        assertEquals(ZhTwNavStrings, NavStringsRegistry.forLanguage("zh-TW"))
        assertEquals(JaNavStrings, NavStringsRegistry.forLanguage("ja"))
        assertEquals("zh", NavStringsRegistry.tagOf(Locale.SIMPLIFIED_CHINESE))
        assertEquals("zh-tw", NavStringsRegistry.tagOf(Locale.TAIWAN))
        assertEquals("zh-tw", NavStringsRegistry.tagOf(Locale.forLanguageTag("zh-Hant")))
        assertEquals("向左转，进入中山路", ZhNavStrings.phrase("turn", "left", "中山路", null, null, null))
        assertEquals("迴轉，進入中山路", ZhTwNavStrings.phrase("uturn", null, "中山路", null, null, null))
        assertEquals("左に曲がります、本町通り に入ります", JaNavStrings.phrase("turn", "left", "本町通り", null, null, null))
        assertEquals("150 米", ZhNavStrings.spokenDistance(150.0, false))
        assertEquals("150 公尺", ZhTwNavStrings.spokenDistance(150.0, false))
        assertEquals("150 メートル", JaNavStrings.spokenDistance(150.0, false))
        assertEquals("500 米后，向右转", ZhNavStrings.inThen("500 米", "向右转"))
        assertEquals("500 メートル先、右に曲がります", JaNavStrings.inThen("500 メートル", "右に曲がります"))
    }

    @Test fun `thai phrases, distances and the registry`() {
        val th = NavStringsRegistry.forLanguage("th")
        assertEquals(ThNavStrings, th)
        assertEquals(ThNavStrings, NavStringsRegistry.forLanguage(NavStringsRegistry.tagOf(java.util.Locale("th", "TH"))))
        assertEquals("เลี้ยวซ้ายเข้าสู่ ถนนสายหลัก", th.phrase("turn", "left", "ถนนสายหลัก", null, null, null))
        assertEquals("เลี้ยวขวา", th.phrase("turn", "right", null, null, null, null))
        assertEquals("ใช้ทางออก 12 มุ่งหน้า Downtown", th.phrase("off ramp", null, null, "Downtown", "12", null))
        assertEquals("ใช้ทางออก 12", th.repeatShort("ใช้ทางออก 12 มุ่งหน้า Downtown"))
        assertEquals("ที่วงเวียน ใช้ทางออกที่ 2 เข้าสู่ Elm St", th.phrase("roundabout", null, "Elm St", null, null, 2))
        assertEquals("150 เมตร", th.spokenDistance(150.0, false))
        assertEquals("2.4 กิโลเมตร", th.spokenDistance(2400.0, false))
        assertEquals("อีก 500 เมตร เลี้ยวขวา", th.inThen("500 เมตร", "เลี้ยวขวา"))
        assertEquals("ใช้ 2 ช่องทางด้านขวา", th.useLanes(LaneSide.RIGHT, 2))
    }

    @Test fun `every registered language produces non-blank nav strings and keeps road names`() {
        val langs = listOf("fr", "de", "es", "ca", "it", "pt", "nl", "ru", "pl", "sv", "uk", "hu", "ro", "zh", "ja", "th", "he")
        for (code in langs) {
            val ns = NavStringsRegistry.forLanguage(code)
            assertEquals("$code should map to its own NavStrings", code, ns.locale.language)
            // Every generated string non-blank for representative maneuvers + values.
            assertTrue("$code turn", ns.phrase("turn", "left", "Main St", null, null, null).isNotBlank())
            assertTrue("$code exit", ns.phrase("off ramp", null, null, "Downtown", "12", null).isNotBlank())
            assertTrue("$code roundabout", ns.phrase("roundabout", null, "Elm St", null, null, 2).isNotBlank())
            assertTrue("$code merge", ns.phrase("merge", null, "I 5", null, null, null).isNotBlank())
            assertTrue("$code uturn", ns.phrase("uturn", null, "Main St", null, null, null).isNotBlank())
            assertTrue("$code dist metric near", ns.spokenDistance(150.0, false).isNotBlank())
            assertTrue("$code dist metric far", ns.spokenDistance(2400.0, false).isNotBlank())
            assertTrue("$code dist imperial", ns.spokenDistance(150.0, true).isNotBlank())
            assertTrue("$code inThen", ns.inThen("X", "Y").isNotBlank())
            assertTrue("$code arrived", ns.arrived().isNotBlank())
            assertTrue("$code startNav", ns.startNav("Z").isNotBlank())
            assertTrue("$code reachedStop", ns.reachedStop("Costco").isNotBlank())
            assertTrue("$code reachedStop blank", ns.reachedStop("").isNotBlank())
            assertTrue("$code fasterRoute", ns.fasterRoute("Z").isNotBlank())
            assertTrue("$code voiceTest", ns.voiceTest().isNotBlank())
            assertTrue("$code lanes plural", ns.useLanes(LaneSide.RIGHT, 2).isNotBlank())
            assertTrue("$code lane single", ns.useLanes(LaneSide.LEFT, 1).isNotBlank())
            // The road NAME is data — it must survive untranslated in the output.
            assertTrue("$code keeps road name", ns.phrase("turn", "left", "Rue de Rivoli", null, null, null).contains("Rue de Rivoli"))
        }
    }

    /** Every non-English table, each line the voice or the card can ask of it, in its own words:
     *  a method a table leaves out falls to the interface default, which leaves the line out or
     *  builds it from the table's own phrases, never to English's words. */
    @Test fun `no other language says an english line`() {
        val markers = listOf(
            // "Continue" alone is Portuguese too ("Continue na Elm St").
            "Then", " then ", "Continue on", "Continue onto", "Continue for", "Route started", "You left your route", "Left the route",
            "Following the route", "Go to the start", "Return to the route", "Rerouting", "Faster route",
            "Couldn't include", "Your destination", "You will arrive", "Follow signs", "At the light",
            "At the next", "At the stop", "Go past", "Parking lot", "Taking the", "to stay on",
        ).map { Regex("\\b" + Regex.escape(it.trim()) + "\\b") }
        for (code in listOf("fr", "de", "es", "ca", "it", "pt", "pt-br", "nl", "ru", "pl", "sv", "uk", "hu", "ro", "zh", "zh-tw", "ja", "th", "he", "fa")) {
            val ns = NavStringsRegistry.forLanguage(code)
            val turn = ns.phrase("turn", "left", "Elm St", null, null, null)
            val exit = ns.phrase("off ramp", null, null, "Sacramento", "52", null)
            val fork = ns.phrase("fork", "slight right", null, "I 80 East, Davis", null, null)
            val lines = buildList {
                for (type in listOf("depart", "arrive", "turn", "end of road", "continue", "new name", "merge", "on ramp",
                    "off ramp", "fork", "roundabout", "exit roundabout", "roundabout turn", "uturn", "notification")) {
                    add(ns.phrase(type, "left", "Elm St", "Sacramento", "52", 2))
                }
                add(ns.ferry()); add(ns.toTrackStart()); add(ns.backToTrack()); add(ns.trackStarted())
                add(ns.trackLeft()); add(ns.trackFollowing())
                if (ns.passLights(1).isNotBlank()) add(ns.lightThen(ns.passLights(1), turn))
                listOfNotNull(ns.atLight(turn), ns.atStop(turn), ns.atNextStop(turn), ns.atNextLight(turn), ns.pastThenNextLight(turn)).forEach(::add)
                add(ns.spokenSign(fork)); add(ns.repeatShort(fork)); add(ns.repeatWithRoute(fork)); add(ns.cue(exit))
                ns.stayOn(fork, "I 80")?.let(::add)
                ns.signDestination(exit)?.let(::add)
                for (m in listOf(30.0, 150.0, 400.0, 1200.0, 3000.0)) {
                    add(ns.spokenDistance(m, true)); add(ns.spokenDistance(m, false))
                    add(ns.spokenLength(m * 5, true)); add(ns.spokenLength(m * 5, false))
                }
                add(ns.inThen(ns.spokenDistance(400.0, false), turn)); add(ns.arrived())
                add(ns.destinationSide(true)); add(ns.startNav(turn)); ns.openerNearStep(turn)?.let(::add)
                add(ns.continueOn("Elm St"))
                ns.continueFor("I 80", ns.spokenLength(9000.0, false))?.let(::add)
                ns.continueAhead(ns.spokenLength(9000.0, false))?.let(::add)
                ns.followSigns(listOf("Sacramento", "Davis"))?.let(::add)
                add(ns.reachedStop("Davis Food Co-op")); add(ns.reachedStop(""))
                add(ns.stopAhead("", true)); add(ns.thenStop(turn, "", false)); add(ns.intoLotThen(true, "", null))
                add(ns.thenNext(turn, exit)); add(ns.thenAfter(turn, exit)); add(ns.thenAfter(turn, ns.destinationWillBe(true)))
                add(ns.intoLot(true)); ns.intoLotShort()?.let(::add)
                add(ns.fasterRoute(turn)); add(ns.voiceTest()); add(ns.rerouting())
                add(ns.fasterRouteAvailable(1)); add(ns.fasterRouteAvailable(5))
                add(ns.stopsNotIncluded()); add(ns.leftYourRoute()); add(ns.destinationAhead())
                add(ns.destinationWillBe(null)); add(ns.destinationWillBe(false))
                add(ns.useLanes(LaneSide.LEFT, 2)); add(ns.useLanesToDo(LaneSide.RIGHT, 1, exit))
            }
            for (line in lines) for (marker in markers) {
                assertTrue("$code says English ${marker.pattern}: $line", !marker.containsMatchIn(line))
            }
        }
    }

    /** OSRM forks are almost always "slight left"/"slight right" — EVERY language's fork phrase must
     *  come out on the correct SIDE for those (the Dutch exact-match on "links"/"rechts" fell to a
     *  hardcoded keep-LEFT at a keep-RIGHT freeway split — a safety bug, audit 2026-07-06). */
    @Test fun `fork guidance keeps the correct side for slight modifiers in every language`() {
        val sideWords = mapOf(
            "en" to ("left" to "right"), "fr" to ("gauche" to "droite"), "de" to ("links" to "rechts"),
            "es" to ("izquierda" to "derecha"), "ca" to ("esquerra" to "dreta"), "it" to ("sinistra" to "destra"), "pt" to ("esquerda" to "direita"),
            "nl" to ("links" to "rechts"), "ru" to ("лев" to "прав"), "pl" to ("lew" to "praw"),
            // Hebrew directional adverbs; the noun "ימין" ends in a FINAL nun (ן), which is NOT a
            // substring of the emitted "ימינה" (medial נ) — so match the emitted forms themselves.
            "sv" to ("vänster" to "höger"), "uk" to ("лів" to "прав"), "he" to ("שמאלה" to "ימינה"),
            "ro" to ("stânga" to "dreapta"), "th" to ("ซ้าย" to "ขวา"),
        )
        for ((code, words) in sideWords) {
            val ns = NavStringsRegistry.forLanguage(code)
            val (l, r) = words
            val keepRight = ns.phrase("fork", "slight right", "I 80", null, null, null).lowercase()
            val keepLeft = ns.phrase("fork", "slight left", "I 80", null, null, null).lowercase()
            assertTrue("$code slight-right fork must mention '$r' (was: $keepRight)", keepRight.contains(r))
            assertTrue("$code slight-right fork must NOT read as left (was: $keepRight)", !keepRight.contains(l) || l == r)
            assertTrue("$code slight-left fork must mention '$l' (was: $keepLeft)", keepLeft.contains(l))
        }
    }

    @Test fun `an english fork says keep left as Google does, never slight`() {
        val en = EnNavStrings
        assertEquals("Keep left toward US 50 East", en.phrase("fork", "slight left", null, "US 50 East", null, null))
        assertEquals("Keep right onto I 80", en.phrase("fork", "slight right", "I 80", null, null, null))
        assertEquals("Keep left", en.phrase("fork", "sharp left", null, null, null, null))
        assertEquals("Keep right", en.phrase("fork", "right", null, null, null, null))
    }

    /** Ukrainian fractional distances take the GENITIVE SINGULAR ("1,2 кілометра"), not the
     *  nominative plural the old 3-form ukPlural returned ("кілометри") — RU/PL had this right. */
    /** Romanian: "de" between a number of 20 or more and its noun, feminine ordinals for the
     *  roundabout exits, and the sign tail after "spre" dropped on a repeat (issue #759). */
    @Test fun `romanian counts and ordinals`() {
        val ro = NavStringsRegistry.forLanguage("ro")
        assertEquals(RoNavStrings, ro)
        assertEquals("200 de metri", ro.spokenDistance(200.0, imperial = false))
        assertEquals("10 metri", ro.spokenDistance(12.0, imperial = false))
        assertEquals("un kilometru", ro.spokenDistance(1000.0, imperial = false))
        assertEquals("1,5 kilometri", ro.spokenDistance(1500.0, imperial = false))
        assertEquals("20 de kilometri", ro.spokenDistance(20000.0, imperial = false))
        // A number whose last two digits are 1 to 19 takes no "de".
        assertEquals("110 metri", ro.spokenDistance(110.0, imperial = false))
        assertEquals("120 de metri", ro.spokenDistance(120.0, imperial = false))
        assertEquals("300 de metri", ro.spokenDistance(300.0, imperial = false))
        assertEquals("În 200 de metri, Virați la dreapta", ro.inThen(ro.spokenDistance(200.0, false), ro.phrase("turn", "right", null, null, null, null)))
        assertEquals("Virați la stânga pe Strada Mare", ro.phrase("turn", "left", "Strada Mare", null, null, null))
        assertEquals("La sensul giratoriu, luați a doua ieșire pe Calea Victoriei", ro.phrase("roundabout", null, "Calea Victoriei", null, null, 2))
        assertEquals("La sensul giratoriu, luați prima ieșire", ro.phrase("roundabout", null, null, null, null, 1))
        assertEquals("Luați ieșirea 12 spre Centru", ro.phrase("off ramp", null, null, "Centru", "12", null))
        assertEquals("Luați ieșirea 12", ro.repeatShort(ro.phrase("off ramp", null, null, "Centru", "12", null)))
        assertEquals("Folosiți cele 2 benzi din dreapta", ro.useLanes(app.vela.core.model.LaneSide.RIGHT, 2))
        assertEquals("Folosiți banda din stânga", ro.useLanes(app.vela.core.model.LaneSide.LEFT, 1))
        assertEquals("Ați ajuns la destinație", ro.arrived())
        assertEquals("Întoarceți-vă pe Strada Mare", ro.phrase("turn", "uturn", "Strada Mare", null, null, null))
    }

    @Test fun `ukrainian fractional km uses genitive singular`() {
        val uk = NavStringsRegistry.forLanguage("uk")
        assertTrue(uk.spokenDistance(1200.0, imperial = false).contains("кілометра"))
        assertTrue(uk.spokenDistance(3000.0, imperial = false).contains("кілометри"))
        assertTrue(uk.spokenDistance(5000.0, imperial = false).contains("кілометрів"))
    }

    @Test fun `the lights lead-in joins the turn in the language's own words`() {
        assertEquals("Go past this light, then turn left", EnNavStrings.lightThen(EnNavStrings.passLights(1), "Turn left"))
        assertEquals("At the light, turn right onto Main Street", EnNavStrings.atLight("Turn right onto Main Street"))
        assertEquals("a language without the phrase says the turn alone", null, RoNavStrings.atLight("Virați la dreapta"))
        assertEquals("Treceți de semafor, apoi virați la stânga", RoNavStrings.lightThen(RoNavStrings.passLights(1), "Virați la stânga"))
        assertEquals("Menj el a közlekedési lámpa mellett, majd fordulj balra", HuNavStrings.lightThen(HuNavStrings.passLights(1), "Fordulj balra"))
    }

    @Test fun `a drive's then is Google's own short sentence after the line`() {
        val en = NavStringsRegistry.forLanguage("en")
        assertEquals("Turn right onto Elm Street. Then you'll turn left", en.thenAfter("Turn right onto Elm Street", "Turn left"))
        assertEquals("Turn right onto Elm Street. Then at the next light, you'll turn left", en.thenAfter("Turn right onto Elm Street", "At the light, turn left"))
        assertEquals("At the stop sign, turn right onto Catalina Drive. Then at the next stop sign, you'll turn left",
            en.thenAfter("At the stop sign, turn right onto Catalina Drive", "At the stop sign, turn left"))
        assertEquals("Take exit 4A. Then you'll use the left lane to keep slight left", en.thenAfter("Take exit 4A", "Use the left lane to keep slight left"))
        assertEquals("Turn left onto 5th Street. Then take the ramp on the right toward I 80 East", en.thenAfter("Turn left onto 5th Street", "Take the ramp on the right toward I 80 East"))
        // A language without a line of its own keeps its one-sentence join.
        val fr = NavStringsRegistry.forLanguage("fr")
        assertEquals(fr.thenNext("Tournez à droite", "Tournez à gauche"), fr.thenAfter("Tournez à droite", "Tournez à gauche"))
    }

    @Test fun `the short cue leads with the exit and the sign`() {
        val en = EnNavStrings
        assertEquals("Ramp toward I 80 E", en.cue("Take the ramp on the right toward I 80 East: Sacramento"))
        assertEquals("Ramp toward CA 113 N", en.cue("Take the ramp on the left toward CA 113 North"))
        assertEquals("Ramp toward Davis", en.cue("Take the ramp toward Davis"))
        assertEquals("Ramp onto I 80", en.cue("Take the ramp on the right onto I 80"))
        assertEquals("Exit 72B toward CA 113 N", en.cue("Take exit 72B toward CA 113 North: Woodland"))
        assertEquals("Exit toward I 5", en.cue("Take the exit toward I 5"))
        assertEquals("Keep left toward I 80 W, CA 99 N", en.cue("Keep left toward I 80 West, CA 99 North"))
        assertEquals("Merge toward US 50 E", en.cue("Merge toward US 50 East"))
        // Google's English text uses the same heads.
        assertEquals("Exit 72B toward CA-113 N/Woodland", en.cue("Take exit 72B toward CA-113 N/Woodland"))
    }

    @Test fun `the short cue leaves other steps and place names alone`() {
        val en = EnNavStrings
        assertEquals("Turn left onto W Covell Blvd", en.cue("Turn left onto W Covell Blvd"))
        assertEquals("At the roundabout, take the 2nd exit onto Elm St", en.cue("At the roundabout, take the 2nd exit onto Elm St"))
        assertEquals("Arrive at your destination", en.cue("Arrive at your destination"))
        assertEquals("Continue", en.cue("Continue"))
        assertEquals("Ramp toward Sacramento North", en.cue("Take the ramp toward Sacramento North"))
        // A language without its own heads gets the spoken form.
        assertEquals("Nehmen Sie die Ausfahrt 15 Richtung Sacramento", DeNavStrings.cue("Nehmen Sie die Ausfahrt 15 Richtung Sacramento"))
    }

    @Test fun `every english ramp, exit and fork phrase has a short cue`() {
        val en = EnNavStrings
        for (mod in listOf(null, "right", "slight right", "left", "slight left")) {
            for (type in listOf("on ramp", "ramp")) {
                assertEquals("Ramp toward I 80 E", en.cue(en.phrase(type, mod, null, "I 80 East: Sacramento", null, null)))
                assertEquals("Ramp onto I 80", en.cue(en.phrase(type, mod, "I 80", null, null, null)))
            }
        }
        assertEquals("Exit 72B toward CA 113 N", en.cue(en.phrase("off ramp", null, null, "CA 113 North: Woodland", "72B", null)))
        assertEquals("Exit toward I 5", en.cue(en.phrase("off ramp", null, null, "I 5", null, null)))
        assertEquals("Keep right toward I 80 E", en.cue(en.phrase("fork", "right", null, "I 80 East", null, null)))
        assertEquals("Merge toward US 50 W", en.cue(en.phrase("merge", null, null, "US 50 West", null, null)))
    }

    @Test fun `catalan navigation phrases and distances`() {
        val ca = NavStringsRegistry.forLanguage("ca")
        assertEquals(CaNavStrings, ca)
        assertEquals("ca", ca.locale.language)
        assertEquals("Gira a l'esquerra per Carrer Major", ca.phrase("turn", "left", "Carrer Major", null, null, null))
        assertEquals("Gira a la dreta", ca.phrase("turn", "right", null, null, null, null))
        assertEquals("A la rotonda, agafa la segona sortida", ca.phrase("roundabout", null, null, null, null, 2))
        assertEquals("150 metres", ca.spokenDistance(150.0, false))
        assertEquals("500 peus", ca.spokenDistance(152.4, true))
        assertEquals("1 quilòmetre", ca.spokenDistance(1000.0, false))
        assertEquals("1,5 quilòmetres", ca.spokenDistance(1500.0, false))
        assertEquals("D'aquí a 300 metres, gira a la dreta", ca.inThen("300 metres", "Gira a la dreta"))
        assertEquals("Utilitza els 2 carrils de la dreta", ca.useLanes(LaneSide.RIGHT, 2))
        assertEquals("S'està recalculant la ruta", ca.rerouting())
        assertEquals("Has arribat", ca.arrived())
    }

}
