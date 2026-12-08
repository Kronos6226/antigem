package ai.antigem.ui.icons

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamlineIconsTest {
    @Test
    fun allIconsHaveUniqueNamesAndValidPaths() {
        val icons = StreamlineIcons.ALL
        assertTrue("Expected at least 50 icons", icons.size >= 50)
        assertEquals("Icon names must be unique", icons.size, icons.map { it.name }.toSet().size)
        icons.forEach { icon ->
            assertTrue("${icon.name} must have a positive viewport width", icon.viewportWidth > 0f)
            assertTrue("${icon.name} must have a positive viewport height", icon.viewportHeight > 0f)
            assertFalse("${icon.name} must have paths", icon.paths.isEmpty())
            icon.paths.forEach { path -> assertTrue("${icon.name} contains a blank path", path.pathData.isNotBlank()) }
        }
    }
}
