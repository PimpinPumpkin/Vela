package app.vela.data

import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.StateObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.concurrent.thread

/**
 * The launch loader in `VelaApp` first touches [TollFile] on a worker thread, which can happen
 * while a recomposition is under way on the main thread. That composition then reads
 * [TollFile.generation] for the route row's toll price.
 */
class TollFileTest {
    @Test fun `snapshot state made on a worker while a composition is open cannot be read in it`() {
        val composition = Snapshot.takeMutableSnapshot()
        try {
            var made: MutableIntState? = null
            thread { made = mutableIntStateOf(0) }.join()
            val state = made!!
            assertThrows(IllegalStateException::class.java) { composition.enter { state.intValue } }
        } finally {
            composition.dispose()
        }
    }

    @Test fun `the toll file first touched on a worker while a composition is open reads there`() {
        // No other unit test touches TollFile, so the worker's touch makes the object, as the
        // launch loader's does.
        val composition = Snapshot.takeMutableSnapshot()
        try {
            thread { TollFile.generation }.join()
            composition.enter { TollFile.generation.value }
        } finally {
            composition.dispose()
        }
        for (f in TollFile::class.java.declaredFields) {
            f.isAccessible = true
            assertFalse(f.name, f.get(TollFile) is StateObject)
        }
    }
}
