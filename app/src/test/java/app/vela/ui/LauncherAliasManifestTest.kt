package app.vela.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** Every name and icon pair `LauncherAlias` can enable is declared in the manifest. A missing one
 *  throws from `setComponentEnabledSetting` the first time someone picks it. */
class LauncherAliasManifestTest {
    @Test
    fun everyFaceHasAnAlias() {
        val manifest = listOf("src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml")
            .map(::File).first { it.exists() }.readText()
        val declared = Regex("""android:name="\.(Launcher\w*)"""").findAll(manifest)
            .map { "app.vela." + it.groupValues[1] }.toSet()
        val faces = LauncherIcon.entries.flatMap { listOf(LauncherFace(false, it), LauncherFace(true, it)) }
            .map { it.alias }.toSet()
        assertEquals(faces, declared)
    }
}
