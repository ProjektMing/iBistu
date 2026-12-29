package edu.bistu.cs4029.ibistu.schedule

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import edu.bistu.cs4029.ibistu.common.ui.theme.InkColorScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 课表文字在浅色、深色和墨水屏模式下均需清晰可读。 */
class TimetableColorsTest {
    @Test
    fun courseTextContrastsWithEveryBackground() {
        for (scheme in listOf(lightColorScheme(), darkColorScheme(), InkColorScheme)) {
            for (hash in -10..10) {
                val (background, foreground) = scheme.courseColors(hash, inkMode = scheme === InkColorScheme)
                val a = background.luminance()
                val b = foreground.luminance()
                assertTrue((maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f) >= 4.5f)
                if (scheme === InkColorScheme) {
                    assertEquals(Color.White, background)
                    assertEquals(Color.Black, foreground)
                }
            }
        }
    }
}
