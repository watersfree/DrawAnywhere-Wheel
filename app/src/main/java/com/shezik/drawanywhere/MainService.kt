/*
DrawAnywhere: An Android application that lets you draw on top of other apps.
Copyright (C) 2025-2026 shezik

This program is free software: you can redistribute it and/or modify it under the
terms of the GNU Affero General Public License as published by the Free Software
Foundation, either version 3 of the License, or any later version.

This program is distributed in the hope that it will be useful, but WITHOUT ANY
WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A
PARTICULAR PURPOSE. See the GNU Affero General Public License for more details.

You should have received a copy of the GNU Affero General Public License along
with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package com.shezik.drawanywhere

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.hardware.input.InputManager
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.round
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.shezik.drawanywhere.view.DismissTargetView
import com.shezik.drawanywhere.view.ToolbarLifecycleOwner
import com.shezik.drawanywhere.view.canvas.NativeDrawCanvasView
import com.shezik.drawanywhere.view.toolbar.ToolbarOverlay
import com.shezik.drawanywhere.view.toolbar.ToolbarBounds
import com.shezik.drawanywhere.view.toolbar.ToolbarOrientation
import com.shezik.drawanywhere.view.toolbar.WheelLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class MainService : Service() {
    companion object {
        private const val NOTIFICATION_ID = 100
        private const val CHANNEL_ID = "default_channel"
        var isRunning: Boolean = false
            private set
    }

    private val toolbarLifecycleOwner = ToolbarLifecycleOwner()
    private lateinit var drawController: DrawController
    private lateinit var windowManager: WindowManager
    private lateinit var canvasView: NativeDrawCanvasView
    private lateinit var canvasParams: LayoutParams
    private lateinit var toolbarView: ToolbarOverlay
    private lateinit var toolbarParams: LayoutParams
    private lateinit var toolbarBounds: ToolbarBounds
    private lateinit var dismissTargetView: DismissTargetView
    private lateinit var preferencesManager: PreferencesManager
    private lateinit var viewModel: DrawViewModel
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val maxTouchOpacity by lazy {
        if (Build.VERSION.SDK_INT >= 31)
            getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch
        else 1f
    }

    override fun onCreate() {
        super.onCreate()

        preferencesManager = PreferencesManager(this)
        val (initialUiState, initialServiceState) = runBlocking {
            preferencesManager.getSavedUiState() to preferencesManager.getSavedServiceState()
        }
        drawController = DrawController(initialUiState.currentPenConfig)
        viewModel = DrawViewModel(
            controller = drawController,
            preferencesManager = preferencesManager,
            initialUiState = initialUiState,
            initialServiceState = initialServiceState,
            stopService = { stopSelf() },
            nearbyEdge = { position ->
                toolbarBounds.nearbyEdge(position.round(), resources.displayMetrics.density)
            },
            containsDismissTarget = { x, y -> dismissTargetView.containsScreenPoint(x, y) },
        )

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, createNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        )

        // -------- Setup native canvas --------
        canvasView = NativeDrawCanvasView(this, drawController, viewModel)
        drawController.onStrokesChanged = { canvasView.invalidate() }

        canvasParams = LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.MATCH_PARENT,
            LayoutParams.TYPE_APPLICATION_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or
                    LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )

        // -------- Setup toolbar (Compose) --------
        toolbarLifecycleOwner.start()
        toolbarView = ToolbarOverlay(this, viewModel)
        toolbarLifecycleOwner.attachTo(toolbarView)

        toolbarParams = LayoutParams(
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT,
            LayoutParams.TYPE_APPLICATION_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or
                    LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }

        applyToolbarLayout()
        // ---------------------------------------

        // -------- Setup dismiss target (shown when dragging toolbar) --------
        dismissTargetView = DismissTargetView(this)
        val dismissSize = (DismissTargetView.SIZE_DP * resources.displayMetrics.density).toInt()
        val dismissParams = LayoutParams(
            dismissSize, dismissSize,
            LayoutParams.TYPE_APPLICATION_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or
                    LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (DismissTargetView.BOTTOM_OFFSET_DP * resources.displayMetrics.density).toInt()
        }
        dismissTargetView.visibility = View.GONE
        // --------------------------------------------------------------------

        toolbarView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (viewModel.uiState.value.toolbarOrientation != ToolbarOrientation.WHEEL) {
                applyToolbarLayout()
            }
        }
        canvasView.visibility = if (initialUiState.canvasVisible) View.VISIBLE else View.GONE
        windowManager.addView(canvasView, canvasParams)
        windowManager.addView(toolbarView, toolbarParams)
        windowManager.addView(dismissTargetView, dismissParams)

        toolbarView.post { if (toolbarView.isAttachedToWindow) applyToolbarLayout() }

        // Observe UI state changes
        serviceScope.launch {
            viewModel.uiState.collect { state ->
                canvasView.visibility = if (state.canvasVisible) View.VISIBLE else View.GONE
                applyToolbarLayout()
            }
        }

        // Observe service state changes
        serviceScope.launch {
            var active: Boolean? = null
            viewModel.serviceState.collect { state ->
                applyToolbarLayout()
                if (active == state.toolbarActive) return@collect
                active = state.toolbarActive
                val targetAlpha = if (state.toolbarActive) 1.0f else DrawViewModel.TOOLBAR_DIM_ALPHA
                toolbarView.animate()
                    .alpha(targetAlpha)
                    .setDuration(DrawViewModel.TOOLBAR_DIM_DURATION_MS)
                    .start()
            }
        }

        // Observe dismiss target
        serviceScope.launch {
            viewModel.dismissTarget.collect { target ->
                when (target) {
                    is DismissTarget.Hidden -> dismissTargetView.hide()
                    is DismissTarget.Visible -> {
                        dismissTargetView.active = target.active
                        dismissTargetView.show()
                    }
                }
            }
        }

        isRunning = true
    }

    private fun applyCanvasPassthrough(passthrough: Boolean, opacity: Float) {
        val params = canvasParams
        val previousFlags = params.flags
        params.flags = if (passthrough)
            params.flags or LayoutParams.FLAG_NOT_TOUCHABLE
        else
            params.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        if (params.flags != previousFlags || params.alpha != opacity) {
            params.alpha = opacity
            if (canvasView.isAttachedToWindow) windowManager.updateViewLayout(canvasView, params)
        }
    }

    private fun applyToolbarLayout() {
        val params = toolbarParams
        val state = viewModel.serviceState.value
        val ui = viewModel.uiState.value
        val wheel = if (ui.toolbarOrientation == ToolbarOrientation.WHEEL)
            WheelLayout.geometry(resources.displayMetrics.density, ui.secondDrawerOpen,
                ui.canvasVisible && state.wheelMode != WheelMode.STOWED,
                state.wheelReduced, Build.VERSION.SDK_INT >= 33)
        else null
        val rounded = state.toolbarPosition.round()
        val bounds = getUsableScreenBounds(windowManager)
        toolbarBounds = ToolbarBounds(
            bounds.left, bounds.top, bounds.right, bounds.bottom,
            wheel?.placementSize(ui.canvasVisible) ?: toolbarView.width,
            wheel?.placementSize(ui.canvasVisible) ?: toolbarView.height,
            wheel?.margin(ui.canvasVisible) ?: 0,
        )
        val (x, y) = toolbarBounds.place(rounded, state.placementEdge(ui))
        if (x != rounded.x || y != rounded.y) {
            viewModel.setToolbarPosition(Offset(x.toFloat(), y.toFloat()))
        }

        // Resolve size and origin before layout. Moving the window in a later layout
        // callback exposes a frame with the small eye drawn at the old top left.
        val stowedEdge = state.dockedEdge.takeIf { ui.snapToEdge && state.wheelMode == WheelMode.STOWED }
        val size = wheel?.windowSize ?: LayoutParams.WRAP_CONTENT
        val placement = wheel?.place(IntOffset(x, y), stowedEdge, ToolbarBounds(
            bounds.left, bounds.top, bounds.right, bounds.bottom, size, size,
        ))
        val left = placement?.window?.x ?: x
        val top = placement?.window?.y ?: y
        // Android can block taps in the transparent corners outside the circular
        // input region. A visible passthrough canvas shares the same opacity limit.
        val eyeOnly = wheel?.eyeOnly == true
        val shared = eyeOnly && ui.canvasVisible && ui.canvasPassthrough && Build.VERSION.SDK_INT >= 33
        val limit = if (shared) WheelLayout.sharedOpacity(maxTouchOpacity) else maxTouchOpacity
        applyCanvasPassthrough(ui.canvasPassthrough, if (ui.canvasPassthrough) limit else 1f)
        val opacity = if (eyeOnly && Build.VERSION.SDK_INT >= 33 &&
            (!ui.canvasVisible || ui.canvasPassthrough)) limit else 1f
        if (params.x != left || params.y != top || params.width != size || params.height != size ||
            params.alpha != opacity) {
            params.alpha = opacity
            params.x = left
            params.y = top
            params.width = size
            params.height = size
            if (toolbarView.isAttachedToWindow) windowManager.updateViewLayout(toolbarView, params)
        }
        toolbarView.updateWheel(wheel, placement?.eye ?: IntOffset.Zero,
            animate = ui.canvasVisible || state.dockedEdge != null)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        toolbarView.post {
            if (toolbarView.isAttachedToWindow) applyToolbarLayout()
        }
    }

    @Suppress("DEPRECATION")
    private fun getUsableScreenBounds(wm: WindowManager): Rect =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = wm.currentWindowMetrics
            val insets = metrics.windowInsets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            val b = metrics.bounds
            Rect(insets.left, insets.top, b.width() - insets.right, b.height() - insets.bottom)
        } else {
            val size = Point()
            wm.defaultDisplay.getSize(size)
            Rect(0, 0, size.x, size.y)
        }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        serviceScope.cancel()
        if (::viewModel.isInitialized) viewModel.onServiceStopped()
        if (::toolbarView.isInitialized && toolbarView.isAttachedToWindow)
            windowManager.removeView(toolbarView)
        if (::canvasView.isInitialized && canvasView.isAttachedToWindow)
            windowManager.removeView(canvasView)
        if (::dismissTargetView.isInitialized && dismissTargetView.isAttachedToWindow)
            windowManager.removeView(dismissTargetView)
        toolbarLifecycleOwner.stop()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.app_name),
            NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun createNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
}
