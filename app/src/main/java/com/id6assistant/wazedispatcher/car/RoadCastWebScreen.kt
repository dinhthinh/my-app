package com.id6assistant.wazedispatcher.car

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Dedicated Android Auto screen rendering a live [WebView] inside the shared [CarSurfaceHost]
 * VirtualDisplay/Presentation with touch click, scroll/pan, zoom, and ActionStrip navigation.
 */
class RoadCastWebScreen(
    carContext: CarContext,
    private val surfaceHost: CarSurfaceHost,
) : Screen(carContext), DefaultLifecycleObserver, CarSurfaceClient {
    private val mainHandler = Handler(Looper.getMainLooper())

    private var hostContainer: FrameLayout? = null
    private var wrapperLayout: FrameLayout? = null
    private var webView: WebView? = null
    private var visibleArea: Rect? = null
    private var loadedUrl: String? = null

    // Synthetic touch drag state for SurfaceCallback.onScroll forwarding
    private var dragActive: Boolean = false
    private var dragDownTimeMs: Long = 0L
    private var dragStartX: Float = 0f
    private var dragStartY: Float = 0f
    private var dragCurrX: Float = 0f
    private var dragCurrY: Float = 0f
    private var dragTotalDx: Float = 0f
    private var dragTotalDy: Float = 0f
    private var dragTouchSlop: Float = 16f

    private val endDragRunnable = Runnable {
        finishSyntheticDrag(cancel = false)
    }

    init {
        lifecycle.addObserver(this)
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                DispatcherRepository.state.collect { state ->
                    val targetUrl = CarWebSettings.normalizeUrl(state.carWebUrl)
                    val wv = webView
                    if (wv != null && loadedUrl != targetUrl) {
                        loadedUrl = targetUrl
                        Log.d(TAG, "URL changed in settings, loading $targetUrl")
                        wv.loadUrl(targetUrl)
                    }
                }
            }
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        surfaceHost.setActiveClient(this)
    }

    override fun onResume(owner: LifecycleOwner) {
        surfaceHost.setActiveClient(this)
        webView?.onResume()
    }

    override fun onPause(owner: LifecycleOwner) {
        finishSyntheticDrag(cancel = true)
        webView?.onPause()
        surfaceHost.clearActiveClient(this)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        finishSyntheticDrag(cancel = true)
        mainHandler.removeCallbacksAndMessages(null)
        surfaceHost.clearActiveClient(this)
        destroyWebView()
    }

    override fun onGetTemplate(): Template {
        val hudAction = Action.Builder()
            .setTitle("HUD")
            .setOnClickListener {
                screenManager.pop()
            }
            .build()

        val backAction = Action.Builder()
            .setTitle("Back")
            .setOnClickListener {
                val wv = webView
                if (wv != null && wv.canGoBack()) {
                    wv.goBack()
                } else {
                    screenManager.pop()
                }
            }
            .build()

        val reloadAction = Action.Builder()
            .setTitle("Reload")
            .setOnClickListener {
                val wv = webView
                if (wv != null) {
                    if (wv.url.isNullOrBlank()) {
                        val url = CarWebSettings.normalizeUrl(DispatcherRepository.state.value.carWebUrl)
                        loadedUrl = url
                        wv.loadUrl(url)
                    } else {
                        wv.reload()
                    }
                }
            }
            .build()

        val builder = NavigationTemplate.Builder()
            .setActionStrip(
                ActionStrip.Builder()
                    .addAction(hudAction)
                    .addAction(backAction)
                    .addAction(reloadAction)
                    .build(),
            )

        if (carContext.carAppApiLevel >= 2) {
            builder.setMapActionStrip(
                ActionStrip.Builder()
                    .addAction(Action.PAN)
                    .build(),
            )
            builder.setPanModeListener { isInPanMode ->
                Log.d(TAG, "Pan mode changed: $isInPanMode")
                if (!isInPanMode) {
                    finishSyntheticDrag(cancel = true)
                }
            }
        }

        return builder.build()
    }

    override fun onAttachToSurface(
        displayContext: Context,
        container: FrameLayout,
        visibleArea: Rect?,
    ) {
        this.hostContainer = container
        this.visibleArea = visibleArea?.let { Rect(it) }
        this.dragTouchSlop = ViewConfiguration.get(displayContext).scaledTouchSlop
            .toFloat()
            .coerceAtLeast(8f)

        val wrapper = wrapperLayout ?: FrameLayout(displayContext).apply {
            setBackgroundColor(BG_COLOR)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        (wrapper.parent as? ViewGroup)?.removeView(wrapper)
        wrapperLayout = wrapper

        val wv = webView ?: createConfiguredWebView(displayContext).also {
            webView = it
        }
        (wv.parent as? ViewGroup)?.removeView(wv)
        wrapper.addView(
            wv,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        container.addView(wrapper)
        container.post { applyVisibleAreaInsets() }
        applyVisibleAreaInsets()

        val desiredUrl = CarWebSettings.normalizeUrl(DispatcherRepository.state.value.carWebUrl)
        if (loadedUrl != desiredUrl) {
            loadedUrl = desiredUrl
            Log.d(TAG, "Loading web page on Android Auto: $desiredUrl")
            wv.loadUrl(desiredUrl)
        }
        wv.onResume()
    }

    override fun onDetachFromSurface(container: FrameLayout) {
        finishSyntheticDrag(cancel = true)
        webView?.onPause()
        wrapperLayout?.let { container.removeView(it) }
        hostContainer = null
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        this.visibleArea = Rect(visibleArea)
        applyVisibleAreaInsets()
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        applyVisibleAreaInsets()
    }

    override fun onSurfaceClick(x: Float, y: Float) {
        val wv = webView ?: return
        finishSyntheticDrag(cancel = true)
        val local = CarWebSurfaceMapper.mapSurfacePointToWeb(
            surfaceX = x,
            surfaceY = y,
            webLeft = wv.left,
            webTop = wv.top,
            webWidth = wv.width,
            webHeight = wv.height,
        ) ?: return

        val now = SystemClock.uptimeMillis()
        dispatchTouch(wv, now, now, MotionEvent.ACTION_DOWN, local.x, local.y)
        dispatchTouch(wv, now, now + 20L, MotionEvent.ACTION_UP, local.x, local.y)
    }

    override fun onSurfaceScroll(distanceX: Float, distanceY: Float) {
        val wv = webView ?: return
        if (wv.width <= 0 || wv.height <= 0) return

        val now = SystemClock.uptimeMillis()
        if (!dragActive) {
            startSyntheticDrag(wv, now)
        }

        val margin = 24f.coerceAtMost(minOf(wv.width, wv.height) / 4f)
        val nextX = dragCurrX - distanceX
        val nextY = dragCurrY - distanceY
        if (nextX < margin || nextX > wv.width - margin ||
            nextY < margin || nextY > wv.height - margin
        ) {
            // Re-center stroke when hitting an edge so continuous scrolling never stalls.
            finishSyntheticDrag(cancel = false)
            startSyntheticDrag(wv, now)
        }

        dragCurrX = (dragCurrX - distanceX).coerceIn(0f, wv.width.toFloat())
        dragCurrY = (dragCurrY - distanceY).coerceIn(0f, wv.height.toFloat())
        dragTotalDx += distanceX
        dragTotalDy += distanceY

        dispatchTouch(wv, dragDownTimeMs, now, MotionEvent.ACTION_MOVE, dragCurrX, dragCurrY)

        mainHandler.removeCallbacks(endDragRunnable)
        mainHandler.postDelayed(endDragRunnable, DRAG_END_DEBOUNCE_MS)
    }

    override fun onSurfaceScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        val wv = webView ?: return
        if (!scaleFactor.isFinite() || scaleFactor <= 0f || scaleFactor == 1f) return
        wv.zoomBy(scaleFactor.coerceIn(0.5f, 2.0f))
    }

    private fun startSyntheticDrag(wv: WebView, nowMs: Long) {
        dragActive = true
        dragDownTimeMs = nowMs
        dragStartX = wv.width / 2f
        dragStartY = wv.height / 2f
        dragCurrX = dragStartX
        dragCurrY = dragStartY
        dragTotalDx = 0f
        dragTotalDy = 0f
        dispatchTouch(wv, dragDownTimeMs, nowMs, MotionEvent.ACTION_DOWN, dragStartX, dragStartY)
    }

    private fun finishSyntheticDrag(cancel: Boolean) {
        mainHandler.removeCallbacks(endDragRunnable)
        if (!dragActive) return
        val wv = webView
        val movedDistance = hypot(
            (dragCurrX - dragStartX).toDouble(),
            (dragCurrY - dragStartY).toDouble(),
        ).toFloat()
        val pendingDx = dragTotalDx
        val pendingDy = dragTotalDy

        dragActive = false
        dragTotalDx = 0f
        dragTotalDy = 0f

        if (wv == null) return
        val now = SystemClock.uptimeMillis()
        if (cancel || movedDistance < dragTouchSlop) {
            // Cancel small sub-slop movements so we never trigger an accidental link tap,
            // and fall back to direct document scroll for discrete/rotary scroll ticks.
            dispatchTouch(wv, dragDownTimeMs, now, MotionEvent.ACTION_CANCEL, dragCurrX, dragCurrY)
            if (!cancel && (pendingDx != 0f || pendingDy != 0f)) {
                wv.scrollBy(pendingDx.roundToInt(), pendingDy.roundToInt())
            }
        } else {
            dispatchTouch(wv, dragDownTimeMs, now, MotionEvent.ACTION_UP, dragCurrX, dragCurrY)
        }
    }

    private fun dispatchTouch(
        wv: WebView,
        downTime: Long,
        eventTime: Long,
        action: Int,
        x: Float,
        y: Float,
    ) {
        val event = MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            wv.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun applyVisibleAreaInsets() {
        val container = hostContainer ?: return
        val wv = webView ?: return
        val containerW = container.width
        val containerH = container.height
        if (containerW <= 0 || containerH <= 0) return

        val area = visibleArea?.let {
            SurfaceRect(it.left, it.top, it.right, it.bottom)
        }
        val contentRect = CarWebSurfaceMapper.computeContentRect(containerW, containerH, area)

        val params = (wv.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        val rightMargin = (containerW - contentRect.right).coerceAtLeast(0)
        val bottomMargin = (containerH - contentRect.bottom).coerceAtLeast(0)
        if (params.leftMargin != contentRect.left ||
            params.topMargin != contentRect.top ||
            params.rightMargin != rightMargin ||
            params.bottomMargin != bottomMargin
        ) {
            params.setMargins(contentRect.left, contentRect.top, rightMargin, bottomMargin)
            wv.layoutParams = params
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createConfiguredWebView(displayContext: Context): WebView {
        val wv = try {
            WebView(displayContext)
        } catch (e: Exception) {
            Log.w(TAG, "WebView(displayContext) failed, falling back to carContext", e)
            WebView(carContext)
        }
        wv.setBackgroundColor(BG_COLOR)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        wv.webChromeClient = WebChromeClient()
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val scheme = request?.url?.scheme?.lowercase()
                return scheme != "http" && scheme != "https"
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                Log.d(TAG, "Page finished: $url")
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                if (request?.isForMainFrame == true) {
                    Log.w(TAG, "Main frame error (${error?.errorCode}): ${error?.description}")
                }
            }
        }
        return wv
    }

    private fun destroyWebView() {
        val wv = webView ?: return
        webView = null
        (wv.parent as? ViewGroup)?.removeView(wv)
        try {
            wv.stopLoading()
            wv.loadUrl("about:blank")
            wv.clearHistory()
            wv.removeAllViews()
            wv.destroy()
        } catch (e: Exception) {
            Log.w(TAG, "WebView destroy failed", e)
        }
        wrapperLayout = null
        loadedUrl = null
    }

    private companion object {
        const val TAG = "RoadCastCarWeb"
        const val BG_COLOR = 0xFF0F172A.toInt()
        const val DRAG_END_DEBOUNCE_MS = 140L
    }
}
