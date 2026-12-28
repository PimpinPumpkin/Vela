package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Scripted transport for the Latin America sources. */
private class LatamHttp(
    val text: (url: String) -> SafetyReply? = { null },
    val binary: (url: String) -> ByteArray? = { null },
) : SafetyHttp {
    override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? = text(url)
    override suspend fun getBytes(url: String, headers: Map<String, String>): ByteArray? = binary(url)
}

private fun latamOk(body: String) = SafetyReply(200, body)

private fun resource(name: String): String =
    LatamAfricaTest::class.java.getResourceAsStream("/safety/$name")!!.readBytes().toString(Charsets.UTF_8)

private fun resourceBytes(name: String): ByteArray =
    LatamAfricaTest::class.java.getResourceAsStream("/safety/$name")!!.readBytes()

class LatamAfricaTest {
    private val window = SafetyWindow(LocalDate.of(2026, 11, 30))

    private fun req(lat: Double, lng: Double) = SafetyRequest(LatLng(lat, lng), window)

    // Colombia ---

    private fun colombiaHttp(): LatamHttp = LatamHttp(text = { url ->
        when {
            url.contains(ColombiaSource.HOMICIDE) -> latamOk(resource("co_bogota_homicidio.json"))
            url.contains(ColombiaSource.HURTO_PERSONAS) -> latamOk(resource("co_bogota_hurto_personas.json"))
            url.contains(ColombiaSource.HURTO_VEHICULOS) -> latamOk(resource("co_bogota_hurto_veh.json"))
            else -> null
        }
    })

    @Test fun `bogota aggregates parse to the expected counts and categories`() = runBlocking {
        val data = ColombiaSource(SafetyFetcher(colombiaHttp())).load(req(4.711, -74.072)) as AreaData
        assertEquals("Bogota", data.areaName)
        assertEquals(AreaUnit.MUNICIPALITY, data.unit)
        assertEquals(1104, data.counts[SafetyCategory.VIOLENCE])
        assertEquals(103177, data.counts[SafetyCategory.THEFT_PERSON])
        assertEquals(7780, data.counts[SafetyCategory.VEHICLE])
        assertEquals(setOf(SafetyCategory.VIOLENCE, SafetyCategory.THEFT_PERSON, SafetyCategory.VEHICLE), data.tracked)
        assertEquals(8_034_649, data.residents)
        assertEquals(ColombiaSource.NATIONAL_PER_1000, data.referencePer1000)
        assertEquals("Nov 2025 to Oct 2026", data.period)
    }

    @Test fun `bogota baseline rates match the national table`() {
        assertEquals(0.2620, ColombiaSource.NATIONAL_PER_1000.getValue(SafetyCategory.VIOLENCE), 0.0001)
        assertEquals(4.8706, ColombiaSource.NATIONAL_PER_1000.getValue(SafetyCategory.THEFT_PERSON), 0.0001)
        assertEquals(0.7821, ColombiaSource.NATIONAL_PER_1000.getValue(SafetyCategory.VEHICLE), 0.0001)
    }

    @Test fun `a malformed colombia reply gives no data without throwing`() = runBlocking {
        val bad = ColombiaSource(SafetyFetcher(LatamHttp(text = { latamOk("[[[") })))
        assertNull(bad.load(req(4.711, -74.072)))
        val down = ColombiaSource(SafetyFetcher(LatamHttp()))
        assertNull(down.load(req(4.711, -74.072)))
        // Outside every covered municipality: no answer, never quiet.
        assertNull(ColombiaSource(SafetyFetcher(colombiaHttp())).load(req(4.711, -72.0)))
    }

    @Test fun `colombia coverage holds bogota and not a point 200 km away`() {
        assertEquals("co-policia", SafetyProfiles.at(LatLng(4.711, -74.072))?.sourceId)
        assertEquals("co-policia", SafetyProfiles.at(LatLng(6.25, -75.60))?.sourceId)
        assertTrue(SafetyProfiles.at(LatLng(6.60, -74.072))?.sourceId != "co-policia")
    }

    // Mexico ---

    private fun mexicoHttp(): LatamHttp {
        val xlsx = resourceBytes("mx_benito_juarez.xlsx")
        return LatamHttp(
            text = { url ->
                if (url == MexicoSource.HISTORICO) {
                    latamOk("<html><a href=\"https://www.gob.mx/cms/uploads/attachment/file/1085040/RNID-Delitos_Municipal-2026-oct2026.xlsx\">x</a></html>")
                } else null
            },
            binary = { if (it.endsWith(".xlsx")) xlsx else null },
        )
    }

    @Test fun `benito juarez rows parse to the expected counts`() = runBlocking {
        val data = MexicoSource(SafetyFetcher(mexicoHttp()), minRows = 40).load(req(19.385, -99.158)) as AreaData
        assertEquals("Mexico City", data.areaName)
        // Mexico City answers for all its alcaldias (residents below are the whole city); the two fixture alcaldias are the whole fixture.
        assertEquals(947, data.counts[SafetyCategory.VIOLENCE])
        assertEquals(1616, data.counts[SafetyCategory.ROBBERY])
        assertEquals(2497, data.counts[SafetyCategory.VEHICLE])
        assertEquals(9_209_944, data.residents)
        assertEquals("Jan 2026 to Oct 2026", data.period)
        // The reference is the fixture file's own national sums over the same months.
        assertEquals(947.0 / 131_946_900.0 * 1000.0, data.referencePer1000.getValue(SafetyCategory.VIOLENCE), 1e-9)
        assertEquals(1616.0 / 131_946_900.0 * 1000.0, data.referencePer1000.getValue(SafetyCategory.ROBBERY), 1e-9)
        assertEquals(2497.0 / 131_946_900.0 * 1000.0, data.referencePer1000.getValue(SafetyCategory.VEHICLE), 1e-9)
    }

    @Test fun `a malformed mexico reply gives no data without throwing`() = runBlocking {
        val bad = MexicoSource(SafetyFetcher(LatamHttp(text = { latamOk("<html>no file here</html>") })))
        assertNull(bad.load(req(19.385, -99.158)))
        val broken = MexicoSource(
            SafetyFetcher(
                LatamHttp(
                    text = { latamOk("<html><a href=\"https://www.gob.mx/cms/uploads/attachment/file/1/RNID-Delitos_Municipal-2026-oct2026.xlsx\">x</a></html>") },
                    binary = { byteArrayOf(1, 2, 3) },
                ),
            ),
        )
        assertNull(broken.load(req(19.385, -99.158)))
    }

    @Test fun `mexico coverage holds guadalajara and not a point 200 km away`() {
        assertEquals("mx-sesnsp", SafetyProfiles.at(LatLng(19.43, -99.13))?.sourceId)
        assertEquals("mx-sesnsp", SafetyProfiles.at(LatLng(20.67, -103.35))?.sourceId)
        assertTrue(SafetyProfiles.at(LatLng(22.5, -103.35))?.sourceId != "mx-sesnsp")
    }

    @Test fun `the xlsx scan reads the fixture rows`() {
        val rows = XlsxScan.rows(resourceBytes("mx_benito_juarez.xlsx")) { _, _ -> true }
        assertEquals(229, rows.size)
        assertEquals(listOf("Año", "Clave_Ent", "Entidad", "Cve. Municipio", "Municipio"), rows[0].first.take(5))
        val bj = rows.filter { it.first[3] == "9014" }
        assertEquals(114, bj.size)
    }

    // Rio ---

    private fun rioHttp(): LatamHttp = LatamHttp(text = { url ->
        if (url == RioSource.URL) latamOk(resource("rio_tail.csv")) else null
    })

    @Test fun `rio capital rows parse to the expected counts and categories`() = runBlocking {
        val data = RioSource(SafetyFetcher(rioHttp())).load(req(-22.951, -43.210)) as AreaData
        assertEquals("Rio de Janeiro", data.areaName)
        assertEquals(AreaUnit.MUNICIPALITY, data.unit)
        assertEquals(28789, data.counts[SafetyCategory.VIOLENCE])
        assertEquals(75685, data.counts[SafetyCategory.ROBBERY])
        assertEquals(22340, data.counts[SafetyCategory.VEHICLE])
        assertEquals(49380, data.counts[SafetyCategory.THEFT_PERSON])
        assertEquals(2301, data.counts[SafetyCategory.BIKE_THEFT])
        assertEquals(6_211_223, data.residents)
        assertEquals("Nov 2025 to Oct 2026", data.period)
        // The fixture holds capital rows only, so the reference equals the same sums over the state population.
        assertEquals(28789.0 / 16_055_174.0 * 1000.0, data.referencePer1000.getValue(SafetyCategory.VIOLENCE), 1e-9)
    }

    @Test fun `rio layout matches the saved reply`() {
        val header = resource("rio_tail.csv").lineSequence().first().split(";").map { it.trim('"') }
        for ((col, i) in RioSource.COL_IDX) assertEquals(col, header[i])
        assertEquals(3, RioSource.IMES)
        assertEquals(6, RioSource.IMUNIC)
    }

    @Test fun `a malformed rio reply gives no data without throwing`() = runBlocking {
        val bad = RioSource(SafetyFetcher(LatamHttp(text = { latamOk("not a csv at all") })))
        assertNull(bad.load(req(-22.951, -43.210)))
        val down = RioSource(SafetyFetcher(LatamHttp()))
        assertNull(down.load(req(-22.951, -43.210)))
    }

    @Test fun `rio coverage holds copacabana and not a point 200 km away`() {
        assertEquals("br-isp", SafetyProfiles.at(LatLng(-22.951, -43.210))?.sourceId)
        assertTrue(SafetyProfiles.at(LatLng(-21.0, -43.0))?.sourceId != "br-isp")
    }

    // Mapper ---

    private fun cat(t: String) = OffenceMapper.map(t)?.category

    @Test fun `spanish and portuguese offence words land in the traveller categories`() {
        assertEquals(SafetyCategory.VIOLENCE, cat("homicidio doloso"))
        assertEquals(SafetyCategory.VIOLENCE, cat("lesiones dolosas"))
        assertEquals(SafetyCategory.VIOLENCE, cat("feminicidio"))
        assertEquals(SafetyCategory.VIOLENCE, cat("violacion simple"))
        assertEquals(SafetyCategory.VIOLENCE, cat("abuso sexual"))
        assertEquals(SafetyCategory.VIOLENCE, cat("lesao corporal dolosa"))
        assertEquals(SafetyCategory.VIOLENCE, cat("estupro"))
        assertEquals(SafetyCategory.VIOLENCE, cat("HOMICIDIO INTENCIONAL O CON DOLO"))
        assertEquals(SafetyCategory.ROBBERY, cat("robo a transeunte en via publica"))
        assertEquals(SafetyCategory.ROBBERY, cat("robo a banco"))
        assertEquals(SafetyCategory.ROBBERY, cat("robo a transportista"))
        assertEquals(SafetyCategory.VEHICLE, cat("robo de vehiculo automotor"))
        assertEquals(SafetyCategory.VEHICLE, cat("robo de autopartes"))
        assertEquals(SafetyCategory.THEFT_PERSON, cat("hurto a personas"))
        assertEquals(SafetyCategory.VEHICLE, cat("HURTO AUTOMOTORES"))
        assertEquals(SafetyCategory.VEHICLE, cat("HURTO MOTOCICLETAS"))
        assertEquals(SafetyCategory.ROBBERY, cat("latrocinio"))
        assertEquals(SafetyCategory.ROBBERY, cat("roubo transeunte"))
        assertEquals(SafetyCategory.VEHICLE, cat("roubo veiculo"))
        assertEquals(SafetyCategory.VEHICLE, cat("furto veiculos"))
        assertEquals(SafetyCategory.THEFT_PERSON, cat("furto transeunte"))
        assertEquals(SafetyCategory.THEFT_PERSON, cat("furto celular"))
        assertEquals(SafetyCategory.BIKE_THEFT, cat("furto bicicleta"))
    }

    @Test fun `non-traveller spanish and portuguese offences stay unmapped`() {
        assertNull(cat("extorsion"))
        assertNull(cat("otros hurtos"))
        assertNull(cat("estelionato"))
    }
}
