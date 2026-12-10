package app.vela.ui.map

import app.vela.ui.PuckStyle
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Test

/** The car map draws the phone's 3D icons from models of its own. */
class PuckModelsCreateTest {
    @Test fun `each 3D icon gets a model of its own, apart from the phone's`() {
        for (shape in listOf(PuckStyle.SHAPE_CAR, PuckStyle.SHAPE_UFO, PuckStyle.SHAPE_SHIP, PuckStyle.SHAPE_DUCK)) {
            val a = PuckModels.create(shape, "blue")
            assertNotNull(shape, a)
            assertNotSame(shape, a, PuckModels.create(shape, "blue"))
            assertNotSame(shape, PuckModels.forShape(shape, "blue"), a)
        }
    }

    @Test fun `the arrow has no model and stays flat`() {
        assertNull(PuckModels.create(PuckStyle.SHAPE_ARROW, "red"))
    }
}
