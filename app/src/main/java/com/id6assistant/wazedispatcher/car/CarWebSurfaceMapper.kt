package com.id6assistant.wazedispatcher.car

data class SurfaceRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

data class LocalPoint(
    val x: Float,
    val y: Float,
)

/**
 * Pure geometry helpers for clamping Android Auto's visibleArea and translating
 * SurfaceCallback coordinates into WebView-local coordinates.
 */
object CarWebSurfaceMapper {
    private const val MIN_VALID_DIMENSION = 60

    fun computeContentRect(
        containerWidth: Int,
        containerHeight: Int,
        visibleArea: SurfaceRect?,
    ): SurfaceRect {
        val safeW = containerWidth.coerceAtLeast(0)
        val safeH = containerHeight.coerceAtLeast(0)
        val full = SurfaceRect(0, 0, safeW, safeH)
        if (visibleArea == null || safeW == 0 || safeH == 0) return full

        val clamped = SurfaceRect(
            left = visibleArea.left.coerceIn(0, safeW),
            top = visibleArea.top.coerceIn(0, safeH),
            right = visibleArea.right.coerceIn(0, safeW),
            bottom = visibleArea.bottom.coerceIn(0, safeH),
        )
        return if (clamped.width >= MIN_VALID_DIMENSION && clamped.height >= MIN_VALID_DIMENSION) {
            clamped
        } else {
            full
        }
    }

    fun mapSurfacePointToWeb(
        surfaceX: Float,
        surfaceY: Float,
        webLeft: Int,
        webTop: Int,
        webWidth: Int,
        webHeight: Int,
    ): LocalPoint? {
        if (webWidth <= 0 || webHeight <= 0) return null
        val localX = surfaceX - webLeft
        val localY = surfaceY - webTop
        if (localX < 0f || localY < 0f || localX > webWidth || localY > webHeight) {
            return null
        }
        return LocalPoint(localX, localY)
    }
}
