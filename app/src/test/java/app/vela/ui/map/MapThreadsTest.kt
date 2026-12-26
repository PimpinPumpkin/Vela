package app.vela.ui.map

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapThreadsTest {
    @Test fun onlyMapLibresWorkersAreWorkers() {
        assertTrue(MapThreads.isWorker("Worker 1"))
        assertTrue(MapThreads.isWorker("Worker 12"))
        for (other in listOf("Worker", "DefaultDispatch", "RenderThread 82", "WM.task-1", "AsyncTask Worker 1", "Worker 1x")) {
            assertFalse(other, MapThreads.isWorker(other))
        }
    }

    @Test fun drawingGoesFirstAndWorkersStayOutOfTheBackground() {
        assertTrue(MapThreads.GL_NICE < MapThreads.WORKER_NICE)
        assertTrue(MapThreads.WORKER_NICE < 10)
    }
}
