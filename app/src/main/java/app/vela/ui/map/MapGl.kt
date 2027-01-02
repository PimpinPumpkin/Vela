package app.vela.ui.map

import android.app.ActivityManager
import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.vela.R
import app.vela.ui.theme.mapCardContainer

/**
 * Whether this device can draw the map at all. MapLibre needs OpenGL ES 3.0. Without it the map's
 * surface stays blank, and its TextureView renderer (Compatibility rendering) throws on its own
 * thread and takes the app down.
 */
internal object MapGl {
    private const val ES3 = 0x30000
    @Volatile private var old: Boolean? = null

    /** True on a graphics chip with no OpenGL ES 3.0. Asks the driver only when the system does not
     *  state 3.0 or newer, once per process. */
    fun tooOld(context: Context): Boolean = old ?: verdict(
        runCatching {
            (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).deviceConfigurationInfo.reqGlEsVersion
        }.getOrDefault(0),
        ::es3Configs,
    ).also { old = it }

    /** [stated] is the system's OpenGL ES version (0 for none stated), [configs] the number of ES 3
     *  surface configs the driver offers, null when it could not be asked. */
    fun verdict(stated: Int, configs: () -> Int?): Boolean = stated < ES3 && configs() == 0

    private fun es3Configs(): Int? = runCatching {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null
        // Never terminated: the display is the process's own, and the interface draws on it.
        val want = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_NONE,
        )
        val n = IntArray(1)
        // An ES 2 driver may refuse the ES 3 bit as unknown, which is the same answer as no config.
        if (EGL14.eglChooseConfig(display, want, 0, arrayOfNulls<EGLConfig>(1), 0, 1, n, 0)) n[0] else 0
    }.getOrNull()
}

/** Said where the map would be, on a device that cannot draw it ([MapGl.tooOld]). */
@Composable
internal fun NoMapNotice(modifier: Modifier = Modifier) {
    Surface(
        // Clear of the map buttons on the right and the key hint in the middle.
        modifier.padding(horizontal = 72.dp).widthIn(max = 420.dp),
        shape = RoundedCornerShape(16.dp),
        color = mapCardContainer(),
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.map_no_gl_title), fontWeight = FontWeight.SemiBold)
            Text(
                stringResource(R.string.map_no_gl_body),
                Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}
