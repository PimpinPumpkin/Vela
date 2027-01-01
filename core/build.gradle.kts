plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "app.vela.core"
    testOptions {
        // The on-demand obf harnesses (ObfSpeedLimitProbeTest, ObfRoadNamesProbeTest) run the real
        // engine on the JVM, and its android.util.Log lines would otherwise throw "not mocked".
        unitTests.isReturnDefaultValues = true
    }
    compileSdk = 37
    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.okhttp)
    implementation(libs.rhino.runtime)
    // OsmAnd obf routing engine (ObfRouteEngine): the router + binary obf reader as plain Java
    // jars, vendored from OsmAndMapCreator's lib (GPLv3, same license as Vela). Gitignored like
    // the sherpa AAR - CI fetches them from the `obf-runtime` infra release; locally copy them in
    // (see CLAUDE.md). Everything else the router needs is already on Android (org.json,
    // kotlin-stdlib) or in this module (kotlinx-serialization). commons-logging + kxml2 are the
    // two desktop assumptions Android does NOT satisfy: OsmAnd logs through commons-logging and
    // instantiates org.kxml2.io.KXmlParser directly (present on a desktop classpath, not visible
    // to apps on modern Android) - both device-caught on the release canary, 2026-07-23.
    // kxml2-vela.jar is upstream kxml2 2.3.0 with its bundled org/xmlpull/** REMOVED - the stock
    // Maven jar duplicates the platform's XmlPullParser interfaces and R8 hard-fails on the
    // library/program split ("Library class android.content.res.XmlResourceParser implements
    // program class org.xmlpull.v1.XmlPullParser").
    // osmand-java.jar comes through :osmand-shaded (its protobuf relocated, so Cronet's can coexist).
    implementation(project(mapOf("path" to ":osmand-shaded", "configuration" to "shadow")))
    implementation(files("libs/osmand-shared-jvm.jar", "libs/gnu-trove-osmand.jar", "libs/kxml2-vela.jar"))
    implementation("commons-logging:commons-logging:1.4.0")

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    // The real org.json for the on-demand obf harness (ObfSpeedLimitProbeTest): the engine reads
    // its region index with JSONArray, and Android's unit-test jar only stubs it.
    testImplementation("org.json:json:20260719")
}

// Forward the trip-audit harness property into the TEST JVM (see NavReplayTest.auditSharedTripLog):
// `-DvelaTrip=…` on the command line sets a GRADLE-daemon property, which the forked test JVM does
// NOT inherit — without this the documented audit command silently skipped the test every time.
tasks.withType<Test>().configureEach {
    System.getProperty("velaTrip")?.let { systemProperty("velaTrip", it) }
    System.getProperty("velaSeg")?.let { systemProperty("velaSeg", it) }
    System.getProperty("velaProbe")?.let { systemProperty("velaProbe", it) }
    System.getProperty("velaObf")?.let { systemProperty("velaObf", it) }
    System.getProperty("velaCells")?.let { systemProperty("velaCells", it) }
    System.getProperty("velaLive")?.let { systemProperty("velaLive", it) }
    System.getProperty("velaChecks")?.let { systemProperty("velaChecks", it) }
    System.getProperty("velaGpx")?.let { systemProperty("velaGpx", it) }
    System.getProperty("velaTrips")?.let { systemProperty("velaTrips", it) }
    System.getProperty("velaTraffic")?.let { systemProperty("velaTraffic", it) }
    // DriveReplayTest: every recorded drive against the accepted summaries (folders outside the repo).
    System.getProperty("velaDrives")?.let { systemProperty("velaDrives", it) }
    System.getProperty("velaDrivesOut")?.let { systemProperty("velaDrivesOut", it) }
    System.getProperty("velaDrivesAccept")?.let { systemProperty("velaDrivesAccept", it) }
    System.getProperty("velaStudy")?.let { systemProperty("velaStudy", it) }
    System.getProperty("velaOne")?.let { systemProperty("velaOne", it) }
    System.getProperty("velaLines")?.let { systemProperty("velaLines", it) }
    System.getProperty("velaNudge")?.let { systemProperty("velaNudge", it) }
    System.getProperty("velaCensus")?.let { systemProperty("velaCensus", it) }
    System.getProperty("velaNoSteps")?.let { systemProperty("velaNoSteps", it) }
    System.getProperty("velaFeedProbe")?.let { systemProperty("velaFeedProbe", it) }
    System.getProperty("velaParity")?.let { systemProperty("velaParity", it) }
    System.getProperty("velaParityCase")?.let { systemProperty("velaParityCase", it) }
    // SearchSpotCheckTest: the live spot checks, one or more cases, and a longer gap between requests.
    System.getProperty("velaSpot")?.let { systemProperty("velaSpot", it) }
    System.getProperty("velaSpotCase")?.let { systemProperty("velaSpotCase", it) }
    System.getProperty("velaSpotGapMs")?.let { systemProperty("velaSpotGapMs", it) }
    // OpenSoonProbeTest: the folder its Google replies are saved in and read from.
    System.getProperty("velaOpenSoon")?.let { systemProperty("velaOpenSoon", it) }
    // World lines (WorldLinesTest, WorldDrivesTest): capture, the live replay, its answer cache.
    System.getProperty("velaCapture")?.let { systemProperty("velaCapture", it) }
    System.getProperty("velaWorld")?.let { systemProperty("velaWorld", it) }
    System.getProperty("velaWorldOnly")?.let { systemProperty("velaWorldOnly", it) }
    System.getProperty("velaWorldCache")?.let { systemProperty("velaWorldCache", it) }
    // Painted-roads bake (PaintedRoadsBakeTest): a whole state's streets need a big heap.
    System.getProperty("velaPaintIn")?.let { systemProperty("velaPaintIn", it); maxHeapSize = "20g" }
    System.getProperty("velaPaintOut")?.let { systemProperty("velaPaintOut", it) }
    // Station tables against saved map/stops replies (OsmStationsTest.replies).
    System.getProperty("velaStations")?.let { systemProperty("velaStations", it) }
    System.getProperty("velaStopReplies")?.let { systemProperty("velaStopReplies", it) }
    System.getProperty("velaStationsOut")?.let { systemProperty("velaStationsOut", it) }
}
