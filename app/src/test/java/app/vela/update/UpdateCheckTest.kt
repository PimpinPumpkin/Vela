package app.vela.update

import app.vela.core.config.VelaLinks
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The channel picks against a stand-in for GitHub: the layout before the nightly and canary
 *  repositories existed, the layout after, and the fallbacks between them. */
class UpdateCheckTest {
    private val pages = mutableMapOf<String, String>()
    private val asked = mutableListOf<String>()
    private val main = "https://api.github.com/repos/PimpinPumpkin/Vela"
    private val nightlyRepo = "https://api.github.com/repos/PimpinPumpkin/vela-nightly"
    private val canaryRepo = "https://api.github.com/repos/PimpinPumpkin/vela-canary"
    private val readmeSha = "a".repeat(40)
    private val canarySha = "072f9b1870a274429af22fdec74dd67a5a7aadc5"
    private val nightlySha = "3e4bef74266d60d336381fcb8626b417392baedb"

    @Before fun reset() {
        VelaLinks.overrides = emptyMap()
        VelaLinks.compiled = emptyMap()
    }

    private fun check() = UpdateCheck({ url -> asked += url; pages[url] ?: error("HTTP 404") }, listOf("arm64-v8a"))

    private fun release(tag: String, body: String, prerelease: Boolean = false, target: String = readmeSha, repo: String = "Vela"): String =
        JSONObject()
            .put("tag_name", tag).put("body", body).put("prerelease", prerelease).put("draft", false)
            .put("target_commitish", target).put("html_url", "https://github.com/PimpinPumpkin/$repo/releases/tag/$tag")
            .put("assets", JSONArray(listOf("vela-maps-all.apk", "vela-maps-arm64.apk").map {
                JSONObject().put("name", it).put("browser_download_url", "https://github.com/PimpinPumpkin/$repo/releases/download/$tag/$it").put("size", 10)
            }))
            .toString()

    private fun refs(vararg tags: String) = JSONArray(tags.map { JSONObject().put("ref", "refs/tags/$it") }).toString()

    private fun canary(code: Int, commitLine: String?, target: String) =
        JSONObject(release("canary", "Canary branch.\n\nversionName: 0.5.${code / 10 - 2000}-canary\nversionCode: $code\n\nLatest change: x" + (commitLine?.let { "\n\ncommit: $it" } ?: ""), target = target))
            .put("tag_name", "canary").toString()

    @Test fun `the commit line wins over target_commitish, which is the release repository's own commit there`() {
        val o = JSONObject(release("v0.5.3400", "Nightly build.\r\n\r\n- A fix\r\n\r\ncommit: $nightlySha\r\n", target = readmeSha))
        assertEquals(nightlySha, commitOf(o))
        assertEquals("Nightly build.\r\n\r\n- A fix", notesOf(o))
    }

    @Test fun `without a commit line the target is the commit, when it is one`() {
        assertEquals(nightlySha, commitOf(JSONObject(release("v0.5.3300", "What's changed", target = nightlySha))))
        assertNull(commitOf(JSONObject(release("v0.5.3300", "What's changed", target = "main"))))
        assertNull("a short hash is not read", commitOf(JSONObject(release("v0.5.3300", "commit: 3e4bef7", target = "main"))))
    }

    @Test fun `before the move, nightly offers the newest app tag here, as older builds do`() {
        pages["$main/git/matching-refs/tags/v0."] = refs("v0.5.3299", "v0.5.3301", "v0.5.3300", "canary")
        pages["$main/releases/tags/v0.5.3301"] = release("v0.5.3301", "Nightly build.", prerelease = true, target = nightlySha)
        pages["$main/releases/tags/v0.5.3300"] = release("v0.5.3300", "What's changed in 0.5.3300", target = nightlySha)
        val picked = check().pick(SelfUpdater.CHANNEL_NIGHTLY, 5250)!!
        assertEquals(5301, picked.versionCode)
        assertTrue(picked.apkUrl.startsWith("https://github.com/PimpinPumpkin/Vela/"))
        assertTrue("the nightly repository is asked first", asked.first().startsWith(nightlyRepo))
    }

    @Test fun `after the move, nightly offers the nightly repository's latest, with its notes between`() {
        pages["$nightlyRepo/releases/latest"] = release("v0.5.3410", "Nightly build.\n\n- Newest\n\ncommit: $nightlySha", repo = "vela-nightly")
        pages["$main/releases/latest"] = release("v0.5.3400", "What's new in 0.5.3400", target = canarySha)
        pages["$nightlyRepo/git/matching-refs/tags/v0."] = refs("v0.5.3390", "v0.5.3405", "v0.5.3410")
        pages["$nightlyRepo/releases/tags/v0.5.3410"] = release("v0.5.3410", "Nightly build.\n\n- Newest\n\ncommit: $nightlySha", repo = "vela-nightly")
        pages["$nightlyRepo/releases/tags/v0.5.3405"] = release("v0.5.3405", "Nightly build.\n\n- Older\n\ncommit: $canarySha", repo = "vela-nightly")
        val picked = check().pick(SelfUpdater.CHANNEL_NIGHTLY, 5400)!!
        assertEquals(5410, picked.versionCode)
        assertEquals(nightlySha, picked.commit)
        assertTrue(picked.apkUrl.startsWith("https://github.com/PimpinPumpkin/vela-nightly/"))
        assertTrue(picked.notes, picked.notes.startsWith("0.5.3410\n\nNightly build.\n\n- Newest\n\n0.5.3405\n\nNightly build.\n\n- Older"))
        assertFalse("the commit line is for the updater", picked.notes.contains("commit:"))
        assertFalse("the main repository's tags are not listed", asked.contains("$main/git/matching-refs/tags/v0."))
        assertFalse("3390 is installed already", asked.contains("$nightlyRepo/releases/tags/v0.5.3390"))
    }

    @Test fun `a stable newer than the nightly repository's latest is offered on nightly`() {
        // Nightlies published here again after a rollback, the nightly repository left behind.
        pages["$nightlyRepo/releases/latest"] = release("v0.5.3410", "commit: $nightlySha", repo = "vela-nightly")
        pages["$main/releases/latest"] = release("v0.5.3500", "What's changed in 0.5.3500", target = canarySha)
        assertEquals(5500, check().pick(SelfUpdater.CHANNEL_NIGHTLY, 5400)!!.versionCode)
    }

    @Test fun `after the move, canary compares the release repositories' commits in the main repository`() {
        pages["$canaryRepo/releases/tags/canary"] = canary(54100, canarySha, target = readmeSha)
        pages["$main/releases/tags/canary"] = canary(53900, null, target = "b".repeat(40))
        pages["$nightlyRepo/releases/latest"] = release("v0.5.3420", "Nightly build.\n\ncommit: $nightlySha", repo = "vela-nightly")
        pages["$main/releases/latest"] = release("v0.5.3400", "What's new", target = canarySha)
        pages["$main/compare/$nightlySha...$canarySha?per_page=1&page=2"] = JSONObject().put("status", "behind").toString()
        val picked = check().pick(SelfUpdater.CHANNEL_CANARY, 5300)!!
        assertEquals(5420, picked.versionCode)
        assertTrue(asked.contains("$main/compare/$nightlySha...$canarySha?per_page=1&page=2"))
    }

    @Test fun `the newer canary of the two is the canary, so a nightly that lacks it is not offered`() {
        pages["$canaryRepo/releases/tags/canary"] = canary(54100, canarySha, target = readmeSha)
        pages["$main/releases/tags/canary"] = canary(53900, null, target = "b".repeat(40))
        pages["$nightlyRepo/releases/latest"] = release("v0.5.3420", "commit: $nightlySha", repo = "vela-nightly")
        pages["$main/compare/$nightlySha...$canarySha?per_page=1&page=2"] = JSONObject().put("status", "diverged").toString()
        val picked = check().pick(SelfUpdater.CHANNEL_CANARY, 5300)!!
        assertEquals(5410, picked.versionCode)
        assertEquals(canarySha, picked.commit)
        assertFalse(picked.notes.contains("commit:"))
    }

    @Test fun `before the canary repository has a release, the canary here is read as before`() {
        pages["$main/releases/tags/canary"] = canary(53900, null, target = canarySha)
        pages["$main/git/matching-refs/tags/v0."] = refs("v0.5.3380")
        pages["$main/releases/tags/v0.5.3380"] = release("v0.5.3380", "Nightly build.", prerelease = true, target = nightlySha)
        val picked = check().pick(SelfUpdater.CHANNEL_CANARY, 5300)!!
        assertEquals(5390, picked.versionCode)
        assertEquals(canarySha, picked.commit)
        assertTrue(picked.apkUrl.startsWith("https://github.com/PimpinPumpkin/Vela/"))
    }

    @Test fun `stable reads the main repository only`() {
        pages["$main/releases/latest"] = release("v0.5.3400", "What's new in 0.5.3400", target = nightlySha)
        pages["$main/git/matching-refs/tags/v0."] = refs("v0.5.3400", "v0.5.3399", "v0.5.3300")
        pages["$main/releases/tags/v0.5.3400"] = release("v0.5.3400", "What's new in 0.5.3400", target = nightlySha)
        pages["$main/releases/tags/v0.5.3399"] = release("v0.5.3399", "Nightly build.", prerelease = true, target = nightlySha)
        val picked = check().pick(SelfUpdater.CHANNEL_STABLE, 5350)!!
        assertEquals(5400, picked.versionCode)
        assertEquals("What's new in 0.5.3400", picked.notes)
        assertTrue(asked.none { it.startsWith(nightlyRepo) || it.startsWith(canaryRepo) })
        assertNull(check().pick(SelfUpdater.CHANNEL_STABLE, 5400))
    }

    @Test fun `a pushed link moves the nightly repository`() {
        VelaLinks.overrides = mapOf(VelaLinks.API_NIGHTLY to "https://api.github.com/repos/Someone/nightlies")
        pages["https://api.github.com/repos/Someone/nightlies/releases/latest"] = release("v0.5.3410", "commit: $nightlySha", repo = "nightlies")
        assertEquals(5410, check().pick(SelfUpdater.CHANNEL_NIGHTLY, 5400)!!.versionCode)
    }
}
