package app.vela.core.data.camera

/**
 * The name shown under a camera title. A row's `source` is a short key ("ga511") that says
 * nothing to a driver, so the agency is read from the address's host first.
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

    fun name(url: String, source: String): String {
        if (url.contains("jamcams.tfl.gov.uk")) return "Transport for London" // served from an S3 bucket, so the host says nothing
        val host = Regex("^https?://([^/:]+)", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1)?.lowercase().orEmpty()
        byHost.firstOrNull { host == it.first || host.endsWith("." + it.first) }?.let { return it.second }
        if (host.isNotEmpty()) return host.removePrefix("www.")
        return source.replace('-', ' ').replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
}
