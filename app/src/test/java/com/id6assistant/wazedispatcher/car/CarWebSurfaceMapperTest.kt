package com.id6assistant.wazedispatcher.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarWebSurfaceMapperTest {
    @Test
    fun `normalizeUrl defaults when blank and prepends https when scheme missing`() {
        assertEquals(CarWebSettings.DEFAULT_WEB_URL, CarWebSettings.normalizeUrl(""))
        assertEquals(CarWebSettings.DEFAULT_WEB_URL, CarWebSettings.normalizeUrl("   "))
        assertEquals(CarWebSettings.DEFAULT_WEB_URL, CarWebSettings.normalizeUrl(null))
        assertEquals("https://example.com/map", CarWebSettings.normalizeUrl("  example.com/map  "))
        assertEquals("http://10.0.2.2:8080", CarWebSettings.normalizeUrl("http://10.0.2.2:8080"))
        assertEquals("https://www.openstreetmap.org", CarWebSettings.normalizeUrl("https://www.openstreetmap.org"))
    }

    @Test
    fun `computeContentRect clamps visibleArea inside container`() {
        val rect = CarWebSurfaceMapper.computeContentRect(
            containerWidth = 1280,
            containerHeight = 720,
            visibleArea = SurfaceRect(-20, 80, 1300, 700),
        )
        assertEquals(SurfaceRect(0, 80, 1280, 700), rect)
    }

    @Test
    fun `computeContentRect falls back to full container when visibleArea is collapsed`() {
        val rect = CarWebSurfaceMapper.computeContentRect(
            containerWidth = 1280,
            containerHeight = 720,
            visibleArea = SurfaceRect(10, 10, 40, 40),
        )
        assertEquals(SurfaceRect(0, 0, 1280, 720), rect)
    }

    @Test
    fun `mapSurfacePointToWeb translates coordinates and rejects out of bounds taps`() {
        val inside = CarWebSurfaceMapper.mapSurfacePointToWeb(
            surfaceX = 320f,
            surfaceY = 180f,
            webLeft = 20,
            webTop = 80,
            webWidth = 1000,
            webHeight = 600,
        )
        assertEquals(LocalPoint(300f, 100f), inside)

        val above = CarWebSurfaceMapper.mapSurfacePointToWeb(
            surfaceX = 320f,
            surfaceY = 40f,
            webLeft = 20,
            webTop = 80,
            webWidth = 1000,
            webHeight = 600,
        )
        assertNull(above)
    }
}
