package dev.kira.ui.chat

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RemoteBrowserCoordinateMappingTest {
    @Test fun mapsMobileViewportWithPillarboxingAccurately() {
        // Canvas is 1000x844, viewport is 390x844 -> scale = 1.0, horizontal pillarbox offset = (1000 - 390) / 2 = 305
        val canvas = IntSize(1000, 844)
        // Tap inside left pillarbox margin returns null
        assertNull(mapCanvasPointToCssViewport(Offset(100f, 400f), canvas, 390, 844))
        // Tap at left edge of fitted frame maps to CSS x=0
        val left = mapCanvasPointToCssViewport(Offset(305f, 100f), canvas, 390, 844)
        assertNotNull(left)
        assertTrue(abs(left.x - 0.0) < 0.01)
        assertTrue(abs(left.y - 100.0) < 0.01)
        // Tap at center maps to (195, 422)
        val center = mapCanvasPointToCssViewport(Offset(500f, 422f), canvas, 390, 844)
        assertNotNull(center)
        assertTrue(abs(center.x - 195.0) < 0.01)
        assertTrue(abs(center.y - 422.0) < 0.01)
    }

    @Test fun mapsDesktopViewportWithLetterboxingAndNaturalScrollDelta() {
        // Canvas is 640x800, viewport is 1280x800 -> scale = 0.5, drawn height = 400, top letterbox = 200
        val canvas = IntSize(640, 800)
        assertNull(mapCanvasPointToCssViewport(Offset(320f, 50f), canvas, 1280, 800))
        val pt = mapCanvasPointToCssViewport(Offset(320f, 400f), canvas, 1280, 800)
        assertNotNull(pt)
        assertEquals(640.0, pt.x, 0.01)
        assertEquals(400.0, pt.y, 0.01)

        // Dragging finger UP (-50px) scrolls page DOWN (+100 CSS px at 0.5 scale)
        val scroll = mapCanvasDragToCssScroll(Offset(0f, -50f), canvas, 1280, 800)
        assertEquals(0.0, scroll.deltaX, 0.01)
        assertEquals(100.0, scroll.deltaY, 0.01)
    }
}
