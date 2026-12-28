package app.vela.core.data.naming

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.data.google.BrowserHeaders.browserHeaders
import app.vela.core.data.google.BrowserHeaders.browserXhrHeaders
import app.vela.core.data.google.BrowserViewport
import app.vela.core.data.google.DirectionsPb
import app.vela.core.data.google.GoogleRefusal
import app.vela.core.data.google.GoogleResponse
import app.vela.core.data.google.MAPS_REFERER
import app.vela.core.data.google.PolylineCodec
import app.vela.core.data.google.at
import app.vela.core.data.google.parse.DirectionsParser
import app.vela.core.model.LatLng
import app.vela.core.model.TravelMode
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Google's lines outside the US, captured from a desk (`google_lines/world/`), for
 * `WorldDrivesTest` and the naming studies. Each trip is asked the way the app asks
 * (`GoogleHealthProbeTest`'s path: the repo's `calibration.json`, `DirectionsPb.build`, the browser
 * headers, `hl=en`), and its top route is written beside the others:
 *
 * - `<name>.txt`: the line, an encoded polyline at 5 decimals, as `VelaCapture` writes it;
 * - `<name>.exits`: Google's exits (`DirectionsParser.exitSigns`), `lat,lng|number|signs|L or R`;
 * - `<name>.names`: Google's step names (`DirectionsParser.stepNames`), as `tileStepCensus` writes them;
 * - one block of `google.steps`: `<name>|meta|<meters>|<typical seconds>|<tolled 0 or 1>`, then each
 *   step as Google words it, `<name>|lat,lng|L or R (its ramp icon)|text`, each name in braces
 *   (`DirectionsParser.stepTexts`), so the reply's steps can be rebuilt from it.
 *
 * On demand only, from a machine Google answers (a datacenter IP is refused):
 *
 *   ./gradlew :core:testDebugUnitTest --tests '*WorldLinesTest' -DvelaCapture=<folder> --rerun-tasks
 *
 * `-DvelaWorldOnly=dublin-1,m25-1` asks only those. `-DvelaTrips=<file>` asks the trips in a file
 * instead (`tripsIn`). Trips run between airports, stations and city centers of major cities, on
 * their main roads.
 */
class WorldLinesTest {
    private data class Trip(val name: String, val from: LatLng, val to: LatLng, val what: String)

    private val trips = listOf(
        // Left-hand traffic.
        Trip("dublin-1", LatLng(53.4273, -6.2436), LatLng(53.2945, -6.1339), "Dublin Airport to Dun Laoghaire: M1, M50 junctions, roundabouts"),
        Trip("sydney-1", LatLng(-33.9461, 151.1772), LatLng(-33.8170, 151.0034), "Sydney Airport to Parramatta: M8, M4"),
        Trip("auckland-1", LatLng(-37.0050, 174.7840), LatLng(-36.8440, 174.7680), "Auckland Airport to Britomart: SH20, SH1"),
        Trip("mumbai-1", LatLng(19.0990, 72.8740), LatLng(18.9220, 72.8347), "Mumbai Airport to the Gateway of India: Western Express Highway, Sea Link"),
        Trip("johannesburg-1", LatLng(-26.1330, 28.2420), LatLng(-26.1076, 28.0527), "OR Tambo to Sandton: R24, N12, N3"),
        Trip("johannesburg-2", LatLng(-26.1076, 28.0567), LatLng(-25.7400, 28.2120), "Sandton to Pretoria: N1 exits"),
        Trip("m25-1", LatLng(51.4720, -0.4880), LatLng(51.1560, -0.1610), "Heathrow to Gatwick: M25 and M23 junctions"),
        Trip("birmingham-1", LatLng(52.4530, -1.7330), LatLng(52.4778, -1.8990), "Birmingham Airport to New Street: M42 junction 6, A45 roundabouts"),
        // Right-hand traffic.
        Trip("berlin-1", LatLng(52.3650, 13.5100), LatLng(52.5250, 13.3690), "BER to Berlin Hauptbahnhof: A113, A100, Dreieck and numbered exits"),
        Trip("munich-1", LatLng(48.3537, 11.7750), LatLng(48.1374, 11.5755), "Munich Airport to Marienplatz: A92, A9, Kreuz"),
        Trip("lyon-1", LatLng(45.7230, 5.0870), LatLng(45.7578, 4.8320), "Lyon Saint-Exupery to Bellecour: A432, A43, sorties, peage"),
        Trip("paris-3", LatLng(49.0040, 2.5710), LatLng(48.7280, 2.3600), "Paris CDG to Orly: A1, A86, A6 sorties"),
        Trip("amsterdam-1", LatLng(52.3080, 4.7620), LatLng(52.3780, 4.9000), "Schiphol to Amsterdam Centraal: A4, A10 ring"),
        Trip("madrid-1", LatLng(40.4910, -3.5930), LatLng(40.4169, -3.7035), "Madrid Barajas to Puerta del Sol: M-40, A-2, M-30"),
        Trip("rome-1", LatLng(41.7950, 12.2510), LatLng(41.8902, 12.4922), "Fiumicino to the Colosseum: A91, GRA uscite"),
        Trip("toronto-1", LatLng(43.6810, -79.6110), LatLng(43.7750, -79.2580), "Pearson to Scarborough: Highway 401 exits by km"),
        Trip("mexico-1", LatLng(19.4350, -99.0820), LatLng(19.4270, -99.1677), "Mexico City Airport to Paseo de la Reforma: Viaducto, Circuito Interior"),
        Trip("saopaulo-1", LatLng(-23.4320, -46.4690), LatLng(-23.5614, -46.6559), "Guarulhos to Avenida Paulista: Ayrton Senna, Marginal Tiete"),
        Trip("seoul-1", LatLng(37.5600, 126.8000), LatLng(37.4979, 127.0276), "Gimpo Airport to Gangnam Station: Olympic-daero"),
        Trip("stockholm-1", LatLng(59.6510, 17.9290), LatLng(59.3300, 18.0580), "Arlanda to Stockholm Central: E4 exits"),
        Trip("warsaw-1", LatLng(52.1700, 20.9730), LatLng(52.2395, 21.0458), "Chopin Airport to the National Stadium: S2, S79"),
        Trip("riyadh-1", LatLng(24.7136, 46.6753), LatLng(24.7230, 46.6650), "Central Riyadh, Al Urubah Road to King Fahd Branch Road: Arabic street names"),
    )

    /** Trips from a file, one `name|lat|lng|lat|lng` a line (from, then to). */
    private fun tripsIn(file: String): List<Trip> = File(file).readLines().filter { it.isNotBlank() }.map { row ->
        val c = row.split('|')
        Trip(c[0], LatLng(c[1].toDouble(), c[2].toDouble()), LatLng(c[3].toDouble(), c[4].toDouble()), "")
    }

    private fun calibration(): Calibration {
        val f = listOf(File("../calibration.json"), File("calibration.json")).first { it.exists() }
        return CalibrationStore.parseBundle(f.readText()) ?: error("calibration.json did not parse")
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .cookieJar(object : CookieJar {
            // The consent cookies the app's own jar seeds (CoreModule), as the health probe sends them.
            private val store = HashMap<String, List<Cookie>>().apply {
                val consent = listOf(
                    Cookie.Builder().domain("google.com").name("SOCS").value("CAESHAgBEhIaAB").path("/").build(),
                    Cookie.Builder().domain("google.com").name("CONSENT").value("YES+").path("/").build(),
                )
                for (h in listOf("www.google.com", "google.com")) put(h, consent)
            }
            @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                store[url.host] = (store[url.host].orEmpty().associateBy { it.name } + cookies.associateBy { it.name }).values.toList()
            }
            @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> = store[url.host].orEmpty()
        })
        .build()

    @Test fun captureWorldLines() {
        val out = System.getProperty("velaCapture")?.let(::File)
        assumeTrue("set -DvelaCapture=<folder>", out != null)
        out!!.mkdirs()
        val only = System.getProperty("velaWorldOnly")?.split(',')?.map { it.trim() }?.toSet()
        val asked = (System.getProperty("velaTrips")?.let(::tripsIn) ?: trips).filter { only == null || it.name in only }
        val cal = calibration()
        BrowserViewport.set(1920, 945)
        try {
            runCatching { http.newCall(Request.Builder().url(cal.sessionWarmUrl).browserHeaders(cal.userAgent, cal.secChUa).build()).execute().use { it.body?.string() } }
            val steps = File(out, "google.steps")
            val blocks = LinkedHashMap<String, StringBuilder>()
            if (steps.exists()) steps.readLines().filter { it.isNotBlank() }.forEach { row -> blocks.getOrPut(row.substringBefore('|')) { StringBuilder() }.append(row).append('\n') }
            try {
                for (t in asked) {
                    Thread.sleep(app.vela.core.util.Jitter.around(7_000L))
                    val url = "${cal.directionsEndpoint}&pb=${URLEncoder.encode(DirectionsPb.build(t.from, t.to, TravelMode.DRIVE, cal.directionsPb), "UTF-8")}"
                    val body = http.newCall(Request.Builder().url(url).browserXhrHeaders(cal.userAgent, cal.secChUa, MAPS_REFERER).build()).execute().use { r ->
                        if (r.code == 403 || GoogleRefusal.refused(r.code, r.request.url)) error("refused: HTTP ${r.code}")
                        if (!r.isSuccessful) { println("WORLDCAP ${t.name} HTTP ${r.code}"); null } else r.body?.string()
                    } ?: continue
                    val root = GoogleResponse.parse(body)
                    // Google gives no driving route in some countries (South Korea): nothing is kept.
                    val top = runCatching { DirectionsParser.parse(root, cal.directionsPaths).firstOrNull() }.getOrNull()
                        ?: run { println("WORLDCAP ${t.name}: no route"); null } ?: continue
                    val route = root.at(0, 1, 0) ?: continue
                    val texts = DirectionsParser.stepTexts(route)
                    File(out, "${t.name}.txt").writeText(PolylineCodec.encode(top.polyline) + "\n")
                    File(out, "${t.name}.exits").writeText(top.exitSigns.joinToString("") { e ->
                        "${e.at.lat},${e.at.lng}|${e.number.orEmpty()}|${e.dest.orEmpty()}|${when (e.left) { true -> "L"; false -> "R"; null -> "" }}\n"
                    })
                    File(out, "${t.name}.names").writeText(top.stepNames.joinToString("") { n ->
                        "${n.at.lat},${n.at.lng}|${n.road.orEmpty()}|${when (n.left) { true -> "L"; false -> "R"; null -> "" }}|${n.kind?.name?.lowercase().orEmpty()}|${if (n.stays) "stay" else ""}\n"
                    })
                    val block = StringBuilder("${t.name}|meta|${top.distanceMeters.toInt()}|${top.durationSeconds.toInt()}|${if (top.tolls != null) 1 else 0}\n")
                    texts.forEach { s -> block.append("${t.name}|${s.at.lat},${s.at.lng}|${when (s.rampLeft) { true -> "L"; false -> "R"; null -> "" }}|${s.text.replace('|', '/')}\n") }
                    blocks[t.name] = block
                    println("WORLDCAP ${t.name}: ${(top.distanceMeters / 1000).toInt()} km, ${(top.durationSeconds / 60).toInt()} min, ${top.polyline.size} points, ${texts.size} steps, ${top.exitSigns.size} exits, tolls=${top.tolls != null} | ${t.what}")
                    texts.forEach { println("WORLDCAP   ${it.text}") }
                }
            } finally {
                steps.writeText(((trips + asked).map { it.name } + blocks.keys).distinct().mapNotNull { blocks[it] }.joinToString(""))
            }
        } finally {
            BrowserViewport.set(1024, 768)
        }
    }
}
