package app.vela.core.replay

import app.vela.core.i18n.NavStringsRegistry
import org.junit.Assert.fail
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Every recorded drive through today's code, against the summaries last accepted. On demand only:
 *
 *   ./gradlew :core:testDebugUnitTest --tests '*DriveReplayTest' --rerun \
 *     -DvelaDrives=<folder of trip files> -DvelaDrivesOut=<folder>
 *
 * Both folders stay outside the repository: trip files hold raw GPS. The trips are the `.csv`
 * files and the `.csv` entries of `.zip` bundles anywhere under the first folder. Each comes out
 * as a masked summary ([DriveMask], [DriveReplay]) in `<out>/run/<date-time>.txt`, with the run's
 * totals in `TOTALS.txt` and every changed line against `<out>/accepted/` in `DIFF.txt`. A changed
 * trip fails the test; `-DvelaDrivesAccept=1` takes the run as the new baseline instead.
 */
class DriveReplayTest {

    @Test fun replayRecordedDrives() {
        val drives = System.getProperty("velaDrives")
        Assume.assumeTrue("set -DvelaDrives=<folder of trip files> to replay recorded drives", !drives.isNullOrBlank())
        val outPath = System.getProperty("velaDrivesOut")
        if (outPath.isNullOrBlank()) fail("set -DvelaDrivesOut=<folder> outside the repository for the summaries")
        val root = File(drives!!).canonicalFile
        val out = File(outPath!!).canonicalFile
        repoRoot()?.let { repo ->
            for (f in listOf(root, out)) {
                if (f.path == repo.path || f.path.startsWith(repo.path + File.separator)) fail("keep the drives and their summaries outside the repository")
            }
        }
        if (!root.isDirectory) fail("no folder at -DvelaDrives")
        val accept = System.getProperty("velaDrivesAccept")?.let { it == "1" || it == "true" } == true
        NavStringsRegistry.setLocale(Locale.ENGLISH)

        val t0 = System.nanoTime()
        val skipped = sortedMapOf<String, Int>()
        val trips = DriveReplay.read(root, out, skipped)
        val tRead = System.nanoTime()
        // Only the summaries this test writes are ever deleted: the .txt files in these two folders.
        fun clear(dir: File) { dir.mkdirs(); dir.listFiles { f -> f.isFile && f.name.endsWith(".txt") }.orEmpty().forEach { it.delete() } }
        val run = File(out, "run").also { clear(it) }
        val accepted = File(out, "accepted")
        val total = DriveReplay.Stats()
        val failed = sortedMapOf<String, String>()
        val totals = ArrayList<String>()
        for (trip in trips) {
            val r = DriveReplay.run(trip)
            if (r.error != null) { failed[trip.id] = r.error; continue }
            total.add(r.stats)
            File(run, "${trip.id}.txt").writeText(r.lines.joinToString("\n", postfix = "\n"))
        }
        val tRun = System.nanoTime()

        // Against the accepted baseline.
        val diffOut = ArrayList<String>()
        val changed = sortedMapOf<String, String>()
        val have = accepted.listFiles { f -> f.name.endsWith(".txt") }.orEmpty().associateBy { it.name }
        val now = run.listFiles { f -> f.name.endsWith(".txt") && f.name != "TOTALS.txt" && f.name != "DIFF.txt" }.orEmpty().associateBy { it.name }
        if (have.isNotEmpty()) {
            for (name in (have.keys + now.keys).sorted()) {
                val id = name.removeSuffix(".txt")
                val a = have[name]?.readLines().orEmpty()
                val b = now[name]?.readLines().orEmpty()
                when {
                    have[name] == null -> { changed[id] = "new trip"; diffOut += "trip $id: new (${b.size} lines)" }
                    now[name] == null -> { changed[id] = "gone"; diffOut += "trip $id: gone from this run" }
                    else -> {
                        val d = DriveReplay.diff(a, b)
                        if (d.isNotEmpty()) {
                            val plus = d.count { it.startsWith("+ ") }; val minus = d.count { it.startsWith("- ") }
                            changed[id] = "+$plus -$minus"
                            diffOut += "trip $id: +$plus -$minus"
                            diffOut += d.map { "  $it" }
                        }
                    }
                }
            }
        }
        val tDiff = System.nanoTime()

        fun ms(a: Long, b: Long) = (b - a) / 1_000_000
        totals += "trips read ${trips.size}, replayed ${trips.size - failed.size}, failed ${failed.size}"
        skipped.forEach { (why, n) -> totals += "left out: $why x$n" }
        failed.forEach { (id, why) -> totals += "failed: $id: $why" }
        totals += "blocks ${total.blocks} (${total.derivedBlocks} with inputs derived from the fixes), engine inputs ${total.inputs}"
        totals += "steps the passes change ${total.stepsTouched} in ${total.blocksTouched} blocks, arrival side differs from the recording in ${total.arrivalSideChanged} blocks"
        totals += "spoken ${total.spoken} now, ${total.recorded} recorded, ${total.same} the same"
        totals += "lane lines ${total.lanesNow} now, ${total.lanesRecorded} recorded"
        totals += "light and stop-sign lines ${total.lightsNow} now, ${total.lightsRecorded} recorded"
        totals += "cards ${total.cardsNow} now, ${total.cardsRecorded} recorded, ${total.cardsSame} the same; swiped ahead ${total.previews}, " +
            "${total.previewsSame} the same; car ${total.carNow} now, ${total.carRecorded} recorded, ${total.carSame} the same"
        totals += "reroutes asked ${total.reroutes} now, ${total.reroutesRecorded} recorded, ${total.reroutesMatched} matched"
        totals += "time: read ${ms(t0, tRead)} ms, replay ${ms(tRead, tRun)} ms, diff ${ms(tRun, tDiff)} ms"
        totals += when {
            have.isEmpty() -> "no accepted baseline yet"
            changed.isEmpty() -> "no change against the accepted baseline"
            else -> "changed against the accepted baseline: ${changed.size} trips: " + changed.entries.joinToString { "${it.key} ${it.value}" }
        }
        File(run, "TOTALS.txt").writeText(totals.joinToString("\n", postfix = "\n"))
        File(run, "DIFF.txt").writeText(diffOut.joinToString("\n", postfix = "\n"))
        totals.forEach { println("[drives] $it") }
        diffOut.take(400).forEach { println("[drives] $it") }
        if (diffOut.size > 400) println("[drives] ... ${diffOut.size - 400} more lines in run/DIFF.txt")

        if (accept) {
            clear(accepted)
            now.values.forEach { it.copyTo(File(accepted, it.name)) }
            println("[drives] accepted ${now.size} trips as the baseline")
        } else if (changed.isNotEmpty()) {
            fail("${changed.size} of ${trips.size} trips changed against the accepted baseline (run/DIFF.txt in the out folder); -DvelaDrivesAccept=1 takes this run")
        }
    }

    /** The checkout the test runs in: the nearest folder up with Gradle's settings file. */
    private fun repoRoot(): File? = generateSequence(File("").absoluteFile.canonicalFile) { it.parentFile }
        .firstOrNull { File(it, "settings.gradle.kts").isFile }
}
