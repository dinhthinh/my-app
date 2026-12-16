package com.id6assistant.wazedispatcher.car

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.car.app.CarContext
import androidx.car.app.Screen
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

class RoadCastCarScreen(
    carContext: CarContext,
    private val surfaceHost: CarSurfaceHost,
) : Screen(carContext), DefaultLifecycleObserver, CarSurfaceClient {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val renderer = CarHudRenderer()

    private var hudView: CarHudView? = null
    private var visibleArea: Rect? = null
    private var lastRunningState: Boolean? = null
    private var currentModel: CarHudUiModel = CarHudUiModel.from(DispatcherRepository.state.value)

    init {
        lifecycle.addObserver(this)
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
        surfaceHost.setActiveClient(this)
        hudView?.invalidate()
    }

    override fun onResume(owner: LifecycleOwner) {
        currentModel = CarHudUiModel.from(DispatcherRepository.state.value)
        surfaceHost.setActiveClient(this)
        hudView?.invalidate()
    }

    override fun onPause(owner: LifecycleOwner) {
        surfaceHost.clearActiveClient(this)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        mainHandler.removeCallbacksAndMessages(null)
        surfaceHost.clearActiveClient(this)
    }

    override fun onAttachToSurface(
        displayContext: Context,
        container: FrameLayout,
        visibleArea: Rect?,
    ) {
        this.visibleArea = visibleArea?.let { Rect(it) }
        currentModel = CarHudUiModel.from(DispatcherRepository.state.value)
        val view = CarHudView(displayContext).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        hudView = view
        container.addView(view)
        view.invalidate()
    }

    override fun onDetachFromSurface(container: FrameLayout) {
        hudView?.let { container.removeView(it) }
        hudView = null
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        this.visibleArea = Rect(visibleArea)
        hudView?.invalidate()
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        hudView?.invalidate()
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

        val webAction = Action.Builder()
            .setTitle("Web")
            .setOnClickListener {
                screenManager.push(RoadCastWebScreen(carContext, surfaceHost))
            }
            .build()

        mainHandler.post { hudView?.invalidate() }

        return NavigationTemplate.Builder()
            .setActionStrip(
                ActionStrip.Builder()
                    .addAction(connectAction)
                    .addAction(webAction)
                    .build(),
            )
            .build()
    }

    private inner class CarHudView(context: Context) : View(context) {
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            renderer.draw(canvas, visibleArea, currentModel)
        }
    }
}
