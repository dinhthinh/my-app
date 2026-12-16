package com.id6assistant.wazedispatcher.car

import android.app.Presentation
import android.content.Context
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer

/**
 * Client hosted inside the session-level Android Auto [VirtualDisplay] + [Presentation].
 */
interface CarSurfaceClient {
    fun onAttachToSurface(displayContext: Context, container: FrameLayout, visibleArea: Rect?)
    fun onDetachFromSurface(container: FrameLayout)
    fun onVisibleAreaChanged(visibleArea: Rect) {}
    fun onStableAreaChanged(stableArea: Rect) {}
    fun onSurfaceClick(x: Float, y: Float) {}
    fun onSurfaceScroll(distanceX: Float, distanceY: Float) {}
    fun onSurfaceFling(velocityX: Float, velocityY: Float) {}
    fun onSurfaceScale(focusX: Float, focusY: Float, scaleFactor: Float) {}
}

/**
 * Owns the single Android Auto [SurfaceCallback], [VirtualDisplay], and [Presentation] for a
 * [androidx.car.app.Session], allowing multiple [androidx.car.app.Screen]s (such as HUD and Web)
 * to swap their rendered [android.view.View] without losing or recreating the host Surface.
 */
class CarSurfaceHost(private val carContext: CarContext) {
    private val mainHandler = Handler(Looper.getMainLooper())

    private var activeSurface: Surface? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var rootContainer: FrameLayout? = null
    private var activeClient: CarSurfaceClient? = null
    private var attachedClient: CarSurfaceClient? = null

    private var visibleArea: Rect? = null
    private var previousVisibleArea: Rect? = null
    private var lastVisibleAreaChangeMs: Long = 0L

    private val surfaceCallback = object : SurfaceCallback {
        override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
            runOnMain {
                Log.d(
                    TAG,
                    "onSurfaceAvailable ${surfaceContainer.width}x${surfaceContainer.height} dpi=${surfaceContainer.dpi}",
                )
                attachSurface(surfaceContainer)
            }
        }

        override fun onVisibleAreaChanged(visibleArea: Rect) {
            runOnMain {
                val now = SystemClock.uptimeMillis()
                val current = this@CarSurfaceHost.visibleArea
                val elapsed = now - lastVisibleAreaChangeMs
                if (current != null &&
                    visibleArea != current &&
                    visibleArea == previousVisibleArea &&
                    elapsed < STALE_BOUNCE_WINDOW_MS
                ) {
                    Log.d(
                        TAG,
                        "Ignoring stale bounce-back visibleArea $visibleArea (${elapsed}ms after $current)",
                    )
                    return@runOnMain
                }
                if (visibleArea != current) {
                    previousVisibleArea = current?.let { Rect(it) }
                    lastVisibleAreaChangeMs = now
                }
                Log.d(TAG, "onVisibleAreaChanged $visibleArea")
                val copy = Rect(visibleArea)
                this@CarSurfaceHost.visibleArea = copy
                attachedClient?.onVisibleAreaChanged(Rect(copy))
            }
        }

        override fun onStableAreaChanged(stableArea: Rect) {
            runOnMain {
                Log.d(TAG, "onStableAreaChanged $stableArea")
                attachedClient?.onStableAreaChanged(Rect(stableArea))
            }
        }

        override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
            runOnMain {
                Log.d(TAG, "onSurfaceDestroyed same=${activeSurface === surfaceContainer.surface}")
                if (activeSurface === surfaceContainer.surface) {
                    releaseSurface()
                }
            }
        }

        override fun onClick(x: Float, y: Float) {
            runOnMain {
                attachedClient?.onSurfaceClick(x, y)
            }
        }

        override fun onScroll(distanceX: Float, distanceY: Float) {
            runOnMain {
                attachedClient?.onSurfaceScroll(distanceX, distanceY)
            }
        }

        override fun onFling(velocityX: Float, velocityY: Float) {
            runOnMain {
                attachedClient?.onSurfaceFling(velocityX, velocityY)
            }
        }

        override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
            runOnMain {
                attachedClient?.onSurfaceScale(focusX, focusY, scaleFactor)
            }
        }
    }

    fun register() {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(surfaceCallback)
    }

    fun currentVisibleArea(): Rect? = visibleArea?.let { Rect(it) }

    fun setActiveClient(client: CarSurfaceClient) {
        runOnMain {
            if (activeClient === client && attachedClient === client) {
                return@runOnMain
            }
            detachCurrentClientLocked()
            activeClient = client
            attachActiveClientIfReadyLocked()
        }
    }

    fun clearActiveClient(client: CarSurfaceClient) {
        runOnMain {
            if (activeClient !== client) return@runOnMain
            detachCurrentClientLocked()
            activeClient = null
        }
    }

    fun release() {
        runOnMain {
            mainHandler.removeCallbacksAndMessages(null)
            try {
                carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
            } catch (e: Exception) {
                Log.w(TAG, "setSurfaceCallback(null) failed", e)
            }
            releaseSurface()
            activeClient = null
        }
    }

    private fun attachSurface(container: SurfaceContainer) {
        val targetSurface = container.surface ?: return
        if (!targetSurface.isValid || container.width <= 0 || container.height <= 0) return

        releaseSurface()
        activeSurface = targetSurface
        visibleArea = null

        val displayManager = carContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val dpi = container.dpi.coerceAtLeast(120)
        val vd = displayManager.createVirtualDisplay(
            "RoadCastCarSurface",
            container.width,
            container.height,
            dpi,
            targetSurface,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
        )
        virtualDisplay = vd

        val pres = Presentation(carContext, vd.display)
        val root = FrameLayout(pres.context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        pres.setContentView(root)
        pres.show()

        presentation = pres
        rootContainer = root

        attachActiveClientIfReadyLocked()
    }

    private fun attachActiveClientIfReadyLocked() {
        val client = activeClient ?: return
        val pres = presentation ?: return
        val root = rootContainer ?: return
        if (attachedClient === client) return
        root.removeAllViews()
        attachedClient = client
        client.onAttachToSurface(pres.context, root, visibleArea?.let { Rect(it) })
    }

    private fun detachCurrentClientLocked() {
        val root = rootContainer
        val client = attachedClient
        if (client != null && root != null) {
            try {
                client.onDetachFromSurface(root)
            } catch (e: Exception) {
                Log.w(TAG, "onDetachFromSurface failed", e)
            }
            root.removeAllViews()
        }
        attachedClient = null
    }

    private fun releaseSurface() {
        detachCurrentClientLocked()
        try {
            presentation?.dismiss()
        } catch (e: Exception) {
            Log.w(TAG, "presentation.dismiss failed", e)
        }
        presentation = null
        rootContainer = null
        try {
            virtualDisplay?.release()
        } catch (e: Exception) {
            Log.w(TAG, "virtualDisplay.release failed", e)
        }
        virtualDisplay = null
        activeSurface = null
        visibleArea = null
        previousVisibleArea = null
        lastVisibleAreaChangeMs = 0L
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private companion object {
        const val TAG = "RoadCastSurfaceHost"
        const val STALE_BOUNCE_WINDOW_MS = 120L
    }
}
