package com.id6assistant.wazedispatcher.car

import android.app.Presentation
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.View
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.id6assistant.wazedispatcher.service.DispatcherRepository
import com.id6assistant.wazedispatcher.service.Id6DispatchService
import com.id6assistant.wazedispatcher.service.TelemetrySourceMode
import kotlinx.coroutines.launch

class RoadCastCarScreen(carContext: CarContext) : Screen(carContext), DefaultLifecycleObserver {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val renderer = CarHudRenderer()

    private var activeSurface: Surface? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var hudView: CarHudView? = null

    private var visibleArea: Rect? = null
    private var previousVisibleArea: Rect? = null
    private var lastVisibleAreaChangeMs: Long = 0L
    private var lastRunningState: Boolean? = null
    private var currentModel: CarHudUiModel = CarHudUiModel.from(DispatcherRepository.state.value)

    private val surfaceCallback = object : SurfaceCallback {
        override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
            runOnMain {
                Log.d(TAG, "onSurfaceAvailable ${surfaceContainer.width}x${surfaceContainer.height} dpi=${surfaceContainer.dpi}")
                attachSurface(surfaceContainer)
            }
        }

        override fun onVisibleAreaChanged(visibleArea: Rect) {
            runOnMain {
                val now = SystemClock.uptimeMillis()
                val current = this@RoadCastCarScreen.visibleArea
                val elapsed = now - lastVisibleAreaChangeMs
                if (current != null &&
                    visibleArea != current &&
                    visibleArea == previousVisibleArea &&
                    elapsed < STALE_BOUNCE_WINDOW_MS
                ) {
                    Log.d(TAG, "Ignoring stale bounce-back visibleArea $visibleArea (${elapsed}ms after $current)")
                    return@runOnMain
                }
                if (visibleArea != current) {
                    previousVisibleArea = current?.let { Rect(it) }
                    lastVisibleAreaChangeMs = now
                }
                Log.d(TAG, "onVisibleAreaChanged $visibleArea")
                this@RoadCastCarScreen.visibleArea = Rect(visibleArea)
                hudView?.invalidate()
            }
        }

        override fun onStableAreaChanged(stableArea: Rect) {
            runOnMain {
                Log.d(TAG, "onStableAreaChanged $stableArea")
                hudView?.invalidate()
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
    }

    init {
        lifecycle.addObserver(this)
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(surfaceCallback)
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                DispatcherRepository.state.collect { state ->
                    val nextModel = CarHudUiModel.from(state)
                    val runningChanged = lastRunningState != state.running
                    lastRunningState = state.running
                    currentModel = nextModel
                    if (runningChanged) {
                        invalidate()
                    }
                    hudView?.invalidate()
                }
            }
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        currentModel = CarHudUiModel.from(DispatcherRepository.state.value)
        hudView?.invalidate()
    }

    override fun onResume(owner: LifecycleOwner) {
        currentModel = CarHudUiModel.from(DispatcherRepository.state.value)
        hudView?.invalidate()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        mainHandler.removeCallbacksAndMessages(null)
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
        releaseSurface()
    }

    override fun onGetTemplate(): Template {
        val isRunning = DispatcherRepository.state.value.running
        val connectAction = Action.Builder()
            .setTitle(if (isRunning) "Disconnect" else "Connect WazeMod")
            .setOnClickListener {
                if (DispatcherRepository.state.value.running) {
                    Id6DispatchService.stop(carContext)
                } else {
                    DispatcherRepository.setSourceMode(TelemetrySourceMode.LIVE_AIDL)
                    Id6DispatchService.startOrReload(carContext)
                }
            }
            .build()

        mainHandler.post { hudView?.invalidate() }

        return NavigationTemplate.Builder()
            .setActionStrip(
                ActionStrip.Builder()
                    .addAction(connectAction)
                    .build(),
            )
            .build()
    }

    private fun attachSurface(container: SurfaceContainer) {
        val targetSurface = container.surface ?: return
        if (!targetSurface.isValid || container.width <= 0 || container.height <= 0) return

        releaseSurface()
        activeSurface = targetSurface
        visibleArea = null
        currentModel = CarHudUiModel.from(DispatcherRepository.state.value)

        val displayManager = carContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val dpi = container.dpi.coerceAtLeast(120)
        val vd = displayManager.createVirtualDisplay(
            "RoadCastCarHud",
            container.width,
            container.height,
            dpi,
            targetSurface,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
        )
        virtualDisplay = vd

        val view = CarHudView(carContext)
        hudView = view

        presentation = Presentation(carContext, vd.display).apply {
            setContentView(view)
            show()
        }
    }

    private fun releaseSurface() {
        try {
            presentation?.dismiss()
        } catch (e: Exception) {
            Log.w(TAG, "presentation.dismiss failed", e)
        }
        presentation = null
        hudView = null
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

    private inner class CarHudView(context: Context) : View(context) {
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            renderer.draw(canvas, visibleArea, currentModel)
        }
    }

    private companion object {
        const val TAG = "RoadCastCar"
        const val STALE_BOUNCE_WINDOW_MS = 120L
    }
}
