package app.vela.core.data.camera

/**
 * The name shown under a camera title. A row's `source` is a short key ("ga511") that says
 * nothing to a driver, so the agency is named by hand or read from the address's host.
 */
object CameraAgency {
    private val byHost = listOf(
        "dot.ca.gov" to "Caltrans",
        "digitraffic.fi" to "Digitraffic Finland",
        "fl511.com" to "Florida 511",
        "511ga.org" to "Georgia 511",
        "511pa.com" to "Pennsylvania 511",
        "511on.ca" to "Ontario 511",
        "wsdot.wa.gov" to "WSDOT",
        "dgt.es" to "DGT Spain",
        "vegvesen.no" to "Statens vegvesen",
        "drivebc.ca" to "DriveBC",
        "tripcheck.com" to "TripCheck Oregon",
        "carsprogram.org" to "511 (CARS)",
        "one.gov.hk" to "Hong Kong Transport Department",
        "dot.state.mn.us" to "MnDOT",
        "travelmidwest.com" to "Travel Midwest",
        "drivenc.gov" to "NCDOT",
    )

    /** By the row's source: the credit a license asks for (`tools/cameras/README.md`), or a name where the host says nothing. */
    private val bySource = mapOf(
        "alertcalifornia" to "ALERTCalifornia | UC San Diego", // CC BY-NC-ND 4.0
        "tfl-jamcam" to "Powered by TfL Open Data",
        "arpa-fvg" to "ARPA FVG - OSMER (CC BY 4.0)",
        "euskadi" to "Open Data Euskadi (CC BY 4.0)",
        "fgc" to "FGC (CC BY 4.0)",
        "qld-flood" to "QLDTraffic (CC BY 4.0)",
        "nsw-maritime" to "Transport for NSW (CC BY 4.0)",
        "hak" to "HAK, \u00a9 OpenStreetMap",
        "dwd" to "Deutscher Wetterdienst",
        "meteogalicia" to "MeteoGalicia",
        "hko" to "Hong Kong Observatory",
        "mlit-river" to "MLIT Japan",
        "mlit-river2" to "MLIT Japan",
        "tw-thb" to "Highway Bureau, Taiwan",
        "tw-freeway" to "Freeway Bureau, Taiwan",
        "tw-wra" to "Water Resources Agency, Taiwan",
        "tw-taipei" to "Taipei City",
        "tw-newtaipei" to "New Taipei City",
        "tw-tainan" to "Tainan City",
        "tw-kaohsiung" to "Kaohsiung City",
        "usgs-river" to "USGS",
        "noaa-buoycam" to "NOAA",
        "txdot-live" to "TxDOT",
    )

    fun name(url: String, source: String): String {
        bySource[source]?.let { return it }
        if (url.contains("jamcams.tfl.gov.uk")) return "Transport for London" // served from an S3 bucket, so the host says nothing
        val host = Regex("^https?://([^/:]+)", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1)?.lowercase().orEmpty()
        if (source == "osm-webcams") return host.removePrefix("www.") + ", \u00a9 OpenStreetMap" // ODbL
        byHost.firstOrNull { host == it.first || host.endsWith("." + it.first) }?.let { return it.second }
        if (host.isNotEmpty()) return host.removePrefix("www.")
        return source.replace('-', ' ').replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
}
