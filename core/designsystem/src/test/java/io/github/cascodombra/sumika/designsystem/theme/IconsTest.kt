package io.github.cascodombra.sumika.designsystem.theme

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorPath
import io.github.cascodombra.sumika.designsystem.components.SumikaIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Icons are built on first use: a wrong path would crash only the screen that shows it. */
class IconsTest {
    @Test
    fun everyIconBuilds() {
        val icons = SumikaIcons::class.java.methods
            .filter { it.returnType == ImageVector::class.java && it.parameterCount == 0 }
            .map { it.invoke(SumikaIcons) as ImageVector }
        assertTrue("found only ${icons.size}", icons.size > 80)
        assertEquals("names repeat", icons.size, icons.map { it.name }.toSet().size)
        for (icon in icons) {
            assertTrue("${icon.name} is empty", icon.root.any { it is VectorPath && it.pathData.size > 1 })
        }
    }
}
