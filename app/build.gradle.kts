import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.baselineprofile)
}

// android.util.Log and friends THROW "not mocked" in a JVM unit test otherwise, which turns a
// logging line inside a runCatching into a mysterious failure of the thing being tested (cost an
// afternoon on the delta applier). Same setting :core has had for the obf engine's logging.
android.testOptions.unitTests.isReturnDefaultValues = true

dependencies {
    testImplementation(libs.junit) // app-module unit tests (SearchGatesTest, DiagScrubTest)
    // Android's org.json is a STUB on the unit-test classpath: every method throws "not mocked",
    // so code that parses JSON (the delta patch header) cannot be tested without a real one.
    testImplementation("org.json:json:20260719")
}

android {
    namespace = "app.vela"
    compileSdk = 37

    defaultConfig {
        // `-PappId=<id>` builds the app under another package name: the Android Auto ownership
        // experiment (2026-09-22, ROADMAP "A Google Play listing") sideloads Vela under the id of
        // an app the account once installed from Play, to learn whether Android Auto's check is
        // Play's library record alone or also the signing certificate. Never a shipped path.
        applicationId = (project.findProperty("appId") as String?)?.takeIf { it.isNotBlank() } ?: "app.vela"
        minSdk = 26
        targetSdk = 35
        // Overridable from CI: -PappVersionCode / -PappVersionName (ci.yml derives them from the
        // run number: 0.5.<run> / (2000+run)*10 since 2026-09-23 (0.4.<run> until 2026-10-08), the last digit being the chip
        // type in a per-chip build, see `splits` below). Defaults are local/dev only.
        versionCode = (project.findProperty("appVersionCode") as String?)?.toIntOrNull() ?: 1
        versionName = (project.findProperty("appVersionName") as String?) ?: "0.3.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }

        // MapTiler key injected from the CI secret (-PmaptilerKey); empty for
        // local builds, in which case the app falls back to the keyless
        // OpenFreeMap basemap. Never stored in the repo.
        buildConfigField(
            "String",
            "MAPTILER_KEY",
            "\"${(project.findProperty("maptilerKey") as String?) ?: ""}\"",
        )

        // Obf region catalog (issue #214): the one offline-routing catalog since the GraphHopper
        // graphs were retired (2026-09-15). Override for
        // local testing with -PobfManifestUrl=http://127.0.0.1:8099/obf-manifest.json (adb reverse).
        buildConfigField(
            "String",
            "OBF_MANIFEST_URL",
            "\"${(project.findProperty("obfManifestUrl") as String?)
                ?: ""}\"",
        )
        // Open building-footprint overlay (Microsoft, ODbL) PMTiles catalog — same override pattern
        // (-PoverlayManifestUrl=http://127.0.0.1:8099/... for local testing via `adb reverse`).
        buildConfigField(
            "String",
            "OVERLAY_MANIFEST_URL",
            "\"${(project.findProperty("overlayManifestUrl") as String?)
                ?: ""}\"",
        )
        // Posted speed-limit overlay (OSM maxspeed, ODbL) PMTiles catalog — the "Speed B" online source that
        // shows a limit WITHOUT the offline routing graph. Same override pattern (-PmaxspeedManifestUrl=…).
        buildConfigField(
            "String",
            "MAXSPEED_MANIFEST_URL",
            "\"${(project.findProperty("maxspeedManifestUrl") as String?)
                ?: ""}\"",
        )
        // Open house-number (address-point) overlay (OpenAddresses) PMTiles catalog — same override pattern
        // (-PaddressManifestUrl=…). Rendered as a SymbolLayer of house numbers where OSM lacks addr:housenumber.
        buildConfigField(
            "String",
            "ADDRESS_MANIFEST_URL",
            "\"${(project.findProperty("addressManifestUrl") as String?)
                ?: ""}\"",
        )
        // Open-data PLACES layer (Overture Places baked to PMTiles, tools/build-places-region.sh) catalog,
        // same override pattern (-PplacesManifestUrl=…). Drawn like the Google ambient dots; Google is asked on tap.
        buildConfigField(
            "String",
            "PLACES_MANIFEST_URL",
            "\"${(project.findProperty("placesManifestUrl") as String?)
                ?: ""}\"",
        )
        // GRID CELLS (SPEC 7.6): half-degree pieces of a region, obf + pack + places slice per cell,
        // pulled by the area picker; same override pattern (-PcellsManifestUrl=...).
        buildConfigField(
            "String",
            "CELLS_MANIFEST_URL",
            "\"${(project.findProperty("cellsManifestUrl") as String?)
                ?: ""}\"",
        )
        // Offline BASEMAP tiles (planetiler bakes of the Geofabrik extracts in the OpenMapTiles schema,
        // .github/workflows/basemap-tiles.yml) catalog, same override pattern (-PbasemapManifestUrl=...).
        // An installed archive replaces the style's tile source where it covers the view.
        buildConfigField(
            "String",
            "BASEMAP_MANIFEST_URL",
            "\"${(project.findProperty("basemapManifestUrl") as String?)
                ?: ""}\"",
        )
        // The GLOBAL low-zoom basemap (`world-lowzoom.yml`): the whole planet's coastlines, water,
        // boundaries and place labels at z0-7, about 11 MB, pulled alongside the first offline
        // download so losing the network away from a saved region is a coarse map and not an empty
        // screen. Same override pattern (-PworldBasemapUrl=...).
        buildConfigField(
            "String",
            "WORLD_BASEMAP_URL",
            "\"${(project.findProperty("worldBasemapUrl") as String?)
                ?: ""}\"",
        )
        // Offline PLACE packs (whole-region POI/address SQLite, pulled with a routing-region download so a
        // state is searchable offline) — same override pattern (-PpoiPackManifestUrl=… via `adb reverse`).
        buildConfigField(
            "String",
            "POI_PACK_MANIFEST_URL",
            "\"${(project.findProperty("poiPackManifestUrl") as String?)
                ?: ""}\"",
        )
        // ALPR/Flock surveillance-camera dataset (DeFlock/OSM). A bundled floor ships in assets/, and the
        // app refreshes from this hosted manifest so camera data updates WITHOUT an app release (weekly CI
        // cron re-bakes + re-hosts). Same override pattern (-PflockManifestUrl=… via `adb reverse`).
        buildConfigField(
            "String",
            "FLOCK_MANIFEST_URL",
            "\"${(project.findProperty("flockManifestUrl") as String?)
                ?: ""}\"",
        )
        // Per-region road features (lights, stop signs, crossings, humps, speed cameras) baked on CI
        // from Geofabrik extracts and hosted on the `road-features` release; the app downloads the
        // file for the region it is in instead of querying Overpass (issue #304). Same override
        // pattern (-ProadFeaturesManifestUrl=… via `adb reverse`).
        buildConfigField(
            "String",
            "ROAD_FEATURES_MANIFEST_URL",
            "\"${(project.findProperty("roadFeaturesManifestUrl") as String?)
                ?: ""}\"",
        )
        // Self-hosted map-font glyphs (Roboto composited over Noto; see ui/map/MapFonts) served
        // from the repo's GitHub Pages — same override pattern (-PmapFontsUrl=http://127.0.0.1:8099
        // via `adb reverse` against a local `python3 -m http.server` on the glyph directory).
        buildConfigField(
            "String",
            "MAP_FONTS_URL",
            "\"${(project.findProperty("mapFontsUrl") as String?)
                ?: ""}\"",
        )
    }

    // Real release signing comes from CI env vars; local dev falls back to the
    // debug keystore so `adb install` still works.
    //   VELA_KEYSTORE_PATH / VELA_KEYSTORE_PASSWORD / VELA_KEY_ALIAS (=vela)
    signingConfigs {
        create("releaseFromEnv") {
            val path = System.getenv("VELA_KEYSTORE_PATH")
            if (!path.isNullOrBlank() && File(path).exists()) {
                storeFile = File(path)
                storePassword = System.getenv("VELA_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("VELA_KEY_ALIAS") ?: "vela"
                keyPassword = System.getenv("VELA_KEYSTORE_PASSWORD")
            }
        }
    }

    // One APK per chip type (2026-09-23, `-PabiSplits`, turned on in CI by the ABI_SPLITS repo
    // variable). Each output adds its chip's digit to the versionCode (ApkChoice.TAGS order:
    // armv7 1, arm64 2, x86 3, x86_64 4; the all-in-one APK keeps 0), so the F-Droid repo sees
    // distinct codes and moving from the all-in-one APK to a chip APK of the same build is an
    // upgrade. Without the flag the build is the single all-in-one APK, as before.
    splits {
        abi {
            isEnable = project.hasProperty("abiSplits")
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
            isUniversalApk = true
        }
    }
    buildTypes {
        release {
            // Always ship release: R8 here is what keeps map scroll/nav smooth
            // (debug builds visibly lag).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            val envSigning = signingConfigs.getByName("releaseFromEnv")
            signingConfig = if (envSigning.storeFile?.exists() == true) {
                envSigning
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // The embedded profile (EmbedArtProfileTask) stays stored: ART reads it straight out of the APK.
    androidResources { noCompress += "prof" }
    buildFeatures {
        compose = true
        buildConfig = true
        // IMapVoice, the car app's interface for taking Vela's voice (car/CarVoiceHandoff).
        aidl = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // The OsmAnd router jar is a desktop artifact and brings desktop payload with it. Three
            // parts can never run or be read on a phone, about 35 MB of the APK together:
            //  - osmand-*.lib, a native library for x86-64 Linux. It is a jar resource at the APK
            //    root, so the ABI filters (which only govern jniLibs) never see it.
            //  - net/osmand/map/regions.ocbf, the world-regions index for OsmAnd's missing-maps
            //    suggestion. ObfRouteEngine never loads it: it pins OsmandRegions(false) and turns
            //    CALCULATE_MISSING_MAPS off.
            //  - net/osmand/render/** resources, OsmAnd's own map renderer styles. Vela draws with
            //    MapLibre. (Only resources are excluded here; classes in that package still dex.)
            // Keep net/osmand/router/** (routing.xml: the profiles and the avoid parameters) and
            // net/osmand/osm/** (the type tables the obf readers parse against).
            excludes += "/osmand-*.lib"
            excludes += "/net/osmand/map/regions.ocbf"
            excludes += "/net/osmand/render/**"
        }
        // The neural-TTS runtime (ONNX Runtime + sherpa-onnx, from the vendored AAR) ships its .so
        // for all 4 ABIs; Vela targets arm64 phones, so drop the other ABIs' copies — they'd add
        // ~65 MB for no device we support. MapLibre and other libs stay multi-ABI (untouched).
        jniLibs {
            excludes += listOf(
                "**/armeabi-v7a/libonnxruntime.so", "**/armeabi-v7a/libsherpa-onnx*.so",
                "**/x86/libonnxruntime.so", "**/x86/libsherpa-onnx*.so",
                "**/x86_64/libonnxruntime.so", "**/x86_64/libsherpa-onnx*.so",
            )
            // The all-in-one APK carries Cronet for ARM only (2026-09-23): x86 emulators and
            // Chromebooks still install and run it, and their Google requests stay on OkHttp
            // (CronetHolder fails to load the library and GoogleTransport falls back). Saves
            // ~14 MB. A per-chip build keeps it: there the x86 APKs carry their own Cronet.
            if (!project.hasProperty("abiSplits")) {
                excludes += listOf("**/x86/libcronet*.so", "**/x86_64/libcronet*.so")
            }
        }
    }
}

dependencies {
    // Two libraries that arrive through others (commons-compress, the car app library) at
    // versions with published advisories; nothing here calls the affected code, the newer
    // versions just clear them. Dependabot's alerts are where these come from.
    constraints {
        implementation("org.apache.commons:commons-lang3:3.21.0")
        implementation("com.google.guava:guava:33.7.2-android")
    }
    // Bakes the committed baseline profile into the APK and AOT-compiles it at install time -
    // the fix for sideloaded nightlies running interpreter-cold until overnight dexopt.
    implementation(libs.androidx.profileinstaller)
    "baselineProfile"(project(":baselineprofile"))

    implementation(project(":core"))

    // sherpa-onnx: in-process neural TTS runtime (runs the downloaded Kokoro model). Vendored AAR
    // (no official Maven artifact; the JitPack coordinate doesn't resolve). Lives in :app because a
    // library module can't consume a local .aar — KokoroSynth sits in :app and bridges into :core's
    // VoiceGuide via an interface. Native .so are arm64-only in the package (see packaging{}).
    implementation(files("libs/sherpa-onnx-1.13.3.aar"))
    // Extracts the Kokoro model's .tar.bz2 at download time (Android has no built-in bzip2/tar).
    implementation("org.apache.commons:commons-compress:1.28.0")

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.webkit)
    // Cronet, Chromium's own network stack, for Google-host requests (app/net/CronetTransport,
    // calibration `useCronet`) and the WebView proxy (`webProxy`). Chromium's OWN prebuilt Release
    // build for the Chrome for Android version in gradle.properties `vela.cronetVersion`, packed into
    // one AAR by scripts/build-cronet-aar.sh (gitignored; CI fetches it from the `cronet-runtime`
    // infra release). Chromium license (BSD) plus third-party licenses, LICENSE inside the AAR.
    // Maven's cronet-embedded stopped at 143 while Vela claims a current Chrome. Its protobuf is
    // shaded inside (org.chromium.net.internal), so nothing clashes with OsmAnd's.
    val cronetVersion = providers.gradleProperty("vela.cronetVersion").get()
    implementation(files("libs/cronet-$cronetVersion.aar"))
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.splashscreen)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.hilt.android)
    implementation(libs.hilt.navigation.compose)
    ksp(libs.hilt.compiler)

    implementation(libs.coil.compose)

    // MapLibre Native — the renderer. Only the app module touches it; :core
    // stays UI-agnostic.
    implementation(libs.maplibre.android)
    implementation(libs.androidx.car.app) // Android Auto (projection): templates + car surface
    implementation(libs.androidx.car.app.projected) // projected host connector (phone → car)

    debugImplementation(libs.androidx.compose.ui.tooling)
}

// On-demand harnesses need their -D properties in the test JVM; Gradle does not forward them
// (the same trap core/build.gradle.kts documents for velaTrip).
tasks.withType<Test>().configureEach {
    listOf("velaPmtiles", "velaLat", "velaLng", "velaArchive", "velaArchiveUrl", "velaPatch", "velaFingerprint", "velaDuck", "velaLayerDump", "velaBasemaps").forEach { k ->
        System.getProperty(k)?.let { systemProperty(k, it) }
    }
}

// The chip digit on each per-chip APK's versionCode (see `splits` in android {}).
androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters
                .firstOrNull { it.filterType == com.android.build.api.variant.FilterConfiguration.FilterType.ABI }
                ?.identifier ?: return@forEach
            val digit = listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64").indexOf(abi) + 1
            val base = (project.findProperty("appVersionCode") as String?)?.toIntOrNull() ?: 1
            output.versionCode.set(base + digit)
        }
    }
}

/**
 * A second copy of the baseline profile, in ART's own format at the path ART reads while it INSTALLS an APK
 * (`assets/art-profile/baseline.prof`, artd kEmbeddedProfileEntry): the hot code is compiled before the first start, with no store,
 * computer or idle night. The androidx copy (assets/dexopt, format 010) only reaches ART after the first start and is compiled the next
 * time the phone idles on its charger, so an app installed by hand ran its animations interpreted until then.
 * The conversion is profileinstaller's own (ProfileTranscoder, 010 P + metadata 002 to 015 S), done here because the installer cannot.
 */
abstract class EmbedArtProfileTask : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE) abstract val compiled: ConfigurableFileCollection
    @get:OutputDirectory abstract val out: DirectoryProperty

    private class Dex(val key: String, val crc: Int, val methods: Int, val hot: ByteArray, val flags: ByteArray) { var types = 0; var typeIds = ByteArray(0); var typeCount = 0 }

    private fun le(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
    private fun ByteBuffer.u2() = short.toInt() and 0xffff
    private fun ByteBuffer.raw(n: Int) = ByteArray(n).also { get(it) }
    private fun ByteArrayOutputStream.u(n: Int, v: Int) { for (i in 0 until n) write((v ushr (8 * i)) and 0xff) }
    private fun inflate(z: ByteArray, size: Int) = ByteArray(size).also { val i = Inflater(); i.setInput(z); check(i.inflate(it) == size) { "short profile body" }; i.end() }

    @TaskAction
    fun embed() {
        val files = compiled.asFileTree.files.map { it.readBytes() }
        val prof = le(files.first { String(it, 0, 8, Charsets.ISO_8859_1) == "pro\u0000010\u0000" }).apply { position(8) }
        val meta = le(files.first { String(it, 0, 8, Charsets.ISO_8859_1) == "prm\u0000002\u0000" }).apply { position(8) }
        val n = prof.get().toInt() and 0xff
        val body = prof.int.let { size -> le(inflate(prof.raw(prof.int), size)) }
        val heads = List(n) { intArrayOf(body.u2(), body.u2(), body.int, body.int, body.int).let { h -> h to String(body.raw(h[0])) } }
        val dexes = heads.map { (h, key) ->
            val hot = body.raw(h[2])
            body.raw(2 * h[1]) // class ids of the old format; ART 12+ wants the type ids of the metadata
            Dex(key, h[3], h[4], hot, body.raw((h[4] * 2 + 7) / 8))
        }
        check(meta.u2() == n) { "profile and metadata disagree" }
        val types = meta.int.let { size -> le(inflate(meta.raw(meta.int), size)) }
        for (d in dexes) {
            types.u2()
            check(String(types.raw(types.u2())) == d.key) { "profile and metadata disagree on ${d.key}" }
            d.types = types.int
            d.typeCount = types.u2()
            d.typeIds = types.raw(2 * d.typeCount)
        }
        val dexSec = ByteArrayOutputStream().apply {
            u(2, n)
            for (d in dexes) {
                val name = d.key.substringAfterLast('!')
                val key = (if (name == "classes.dex" || name.endsWith(".apk")) "base.apk" else "base.apk!$name").toByteArray()
                u(4, d.crc); u(4, d.types); u(4, d.methods); u(2, key.size); write(key)
            }
        }
        val classSec = ByteArrayOutputStream().apply { dexes.forEachIndexed { i, d -> u(2, i); u(2, d.typeCount); write(d.typeIds) } }
        // Flags 7 = hot, startup, post startup; the two bitmaps follow in the old format's order.
        val methodSec = ByteArrayOutputStream().apply { dexes.forEachIndexed { i, d -> u(2, i); u(4, 2 + d.flags.size + d.hot.size); u(2, 7); write(d.flags); write(d.hot) } }
        val head = ByteArrayOutputStream().apply { write("pro\u0000015\u0000".toByteArray(Charsets.ISO_8859_1)); u(4, 3) }
        val data = ByteArrayOutputStream()
        for ((type, sec) in listOf(0 to dexSec, 2 to classSec, 3 to methodSec)) {
            val z = ByteArrayOutputStream().also { o -> DeflaterOutputStream(o).use { it.write(sec.toByteArray()) } }.toByteArray()
            head.u(4, type); head.u(4, 12 + 3 * 16 + data.size()); head.u(4, z.size); head.u(4, sec.size())
            data.write(z)
        }
        val f = out.get().asFile.resolve("art-profile/baseline.prof")
        f.parentFile.mkdirs()
        f.writeBytes(head.toByteArray() + data.toByteArray())
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        val name = variant.name.replaceFirstChar { it.uppercase() }
        val embed = tasks.register<EmbedArtProfileTask>("embed${name}ArtProfile") {
            compiled.from(Callable { tasks.named("compile${name}ArtProfile") })
        }
        variant.sources.assets?.addGeneratedSourceDirectory(embed, EmbedArtProfileTask::out)
    }
}
