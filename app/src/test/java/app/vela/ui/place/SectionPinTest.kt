package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Test

class SectionPinTest {
    @Test fun theSectionUnderTheRowIsTheLastOneThatReachedIt() {
        assertEquals(-1, sectionAt(listOf(300f, 900f), 200f))
        assertEquals(0, sectionAt(listOf(150f, 900f), 200f))
        assertEquals(1, sectionAt(listOf(-500f, 201f, null), 200f))
        assertEquals(-1, sectionAt(emptyList(), 200f))
    }
}
