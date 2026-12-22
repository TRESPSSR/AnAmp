// SPDX-License-Identifier: GPL-3.0-or-later

package nl.mattix.alpaca.ui.window

import androidx.compose.ui.unit.IntRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FilledVisualizerBoundsTest {
    private val screen = WindowScreen(width = 336, height = 720, safeTop = 18, safeBottom = 695)

    @Test
    fun followsTheFilledSkinWidthAndLeavesItsEqualizerUncovered() {
        val skin = IntRect(8, 18, 328, 548)
        assertEquals(IntRect(8, 548, 328, 688), filledVisualizerBounds(screen, skin, 140, GenFrame))
    }

    @Test
    fun clipsRoundingAtTheEdgesAndKeepsTheFrameAboveNavigation() {
        val skin = IntRect(-1, 18, 337, 572)
        assertEquals(IntRect(0, 572, 336, 695), filledVisualizerBounds(screen, skin, 140, PleditWindowFrame))
    }

    @Test
    fun waitsForTheShorterSkinLayoutAfterTogglingDoubleSize() {
        val skin = IntRect(0, 18, 336, 694)
        assertNull(filledVisualizerBounds(screen, skin, 140, GenFrame))
    }
}
