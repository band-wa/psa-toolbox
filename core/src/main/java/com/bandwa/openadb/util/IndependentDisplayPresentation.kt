package com.bandwa.openadb.util

import android.app.ActivityManager
import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class IndependentDisplayPresentation(
    context: Context,
    display: android.view.Display,
    private val targetPackage: String
) : Presentation(context, display) {
    companion object {
        private const val TAG = "IndependentDisplay"
        private const val VIRTUAL_DISPLAY_NAME = "IndependentAppDisplay"

        var offsetX = 0f

        var offsetY = 0f

        var scale = 1.0f

        private var activePresentation: IndependentDisplayPresentation? = null

        val isActive: Boolean get() = activePresentation != null

        fun dismissActive() {
            activePresentation?.dismiss()
            activePresentation = null
        }

        fun applyAdjustments() {
            activePresentation?.applyWindowLayout()
        }

        fun loadFromPrefs(context: android.content.Context) {
            val prefs = context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
            offsetX = prefs.getFloat(KEY_OFFSET_X, 0f)
            offsetY = prefs.getFloat(KEY_OFFSET_Y, 0f)
            scale = prefs.getFloat(KEY_SCALE, 1.0f)
        }

        fun saveToPrefs(context: android.content.Context) {
            val prefs = context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
            prefs.edit()
                .putFloat(KEY_OFFSET_X, offsetX)
                .putFloat(KEY_OFFSET_Y, offsetY)
                .putFloat(KEY_SCALE, scale)
                .apply()
        }

        private const val PREFS_NAME = "MyPrefs"
        private const val KEY_OFFSET_X = "indie_offset_x"
        private const val KEY_OFFSET_Y = "indie_offset_y"
        private const val KEY_SCALE = "indie_scale"
    }

    private var virtualDisplay: VirtualDisplay? = null
    private lateinit var surfaceView: SurfaceView
    private var displayWidth: Int = 0
    private var displayHeight: Int = 0
    private var displayDensity: Int = 0

    private var session: Job? = null
    private val activityManager = context.getSystemService(ActivityManager::class.java)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        loadFromPrefs(context)

        val metrics = DisplayMetrics()
        display?.getRealMetrics(metrics)
        displayWidth = metrics.widthPixels
        displayHeight = metrics.heightPixels
        displayDensity = metrics.densityDpi

        window?.let { w ->
            w.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            w.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
            w.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                w.attributes.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                w.setDecorFitsSystemWindows(false)
                w.insetsController?.let { controller ->
                    controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                    controller.systemBarsBehavior =
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            } else {
                @Suppress("DEPRECATION")
                w.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_FULLSCREEN
                        or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    )
            }

            w.setLayout(
                android.widget.RelativeLayout.LayoutParams.MATCH_PARENT,
                android.widget.RelativeLayout.LayoutParams.MATCH_PARENT
            )
            w.setGravity(Gravity.TOP or Gravity.START)
        }

        applyWindowLayout()

        val layout = android.widget.RelativeLayout(context)
        layout.layoutParams = android.widget.RelativeLayout.LayoutParams(
            android.widget.RelativeLayout.LayoutParams.MATCH_PARENT,
            android.widget.RelativeLayout.LayoutParams.MATCH_PARENT
        )

        surfaceView = SurfaceView(context)
        surfaceView.id = View.generateViewId()
        val surfaceParams = android.widget.RelativeLayout.LayoutParams(
            android.widget.RelativeLayout.LayoutParams.MATCH_PARENT,
            android.widget.RelativeLayout.LayoutParams.MATCH_PARENT
        )
        layout.addView(surfaceView, surfaceParams)

        setContentView(layout)
        setupSurfaceView()
    }

    private var surfaceCreatedCalled = false

    private fun setupSurfaceView() {
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                val w = surfaceView.width.coerceAtLeast((displayWidth * scale).toInt().coerceAtLeast(1))
                val h = surfaceView.height.coerceAtLeast((displayHeight * scale).toInt().coerceAtLeast(1))
                createVirtualDisplay(holder.surface, w, h)
                surfaceCreatedCalled = true
            }

            override fun surfaceChanged(
                holder: SurfaceHolder,
                format: Int,
                width: Int,
                height: Int
            ) {
                if (surfaceCreatedCalled && virtualDisplay != null) {
                    try {
                        virtualDisplay?.resize(width, height, displayDensity)
                    } catch (e: Exception) {
                        Log.e(TAG, "resize VirtualDisplay failed: ${e.message}")
                    }
                }
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                releaseVirtualDisplay()
            }
        })
    }

    private fun createVirtualDisplay(surface: Surface, width: Int, height: Int) {
        releaseVirtualDisplay()
        session = CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                val dm = context.getSystemService(DisplayManager::class.java)
                val vd = checkNotNull(dm.createVirtualDisplay(
                    VIRTUAL_DISPLAY_NAME, width, height, displayDensity, surface,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
                ))
                virtualDisplay = vd
                val id = vd.display.displayId
                check(placeApp(id)) { "Target did not appear on display $id" }
                activePresentation = this@IndependentDisplayPresentation
                Toast.makeText(context, "独立投屏已启动", Toast.LENGTH_SHORT).show()
                Log.i(TAG, "$targetPackage ready on display $id")
                monitorTask(id)
            } catch (e: Exception) {
                if (isActive) {
                    Log.e(TAG, "Independent projection failed", e)
                    Toast.makeText(context, "独立投屏失败", Toast.LENGTH_SHORT).show()
                    dismiss()
                }
            }
        }
    }

    private fun releaseVirtualDisplay() {
        if (activePresentation === this) activePresentation = null
        session?.cancel()
        session = null
        virtualDisplay?.release()
        virtualDisplay = null
    }

    fun applyWindowLayout() {
        val w = window ?: return
        val attrs = w.attributes
        attrs.gravity = Gravity.TOP or Gravity.START
        attrs.x = offsetX.toInt()
        attrs.y = offsetY.toInt()
        attrs.width = (displayWidth * scale).toInt().coerceAtLeast(1)
        attrs.height = (displayHeight * scale).toInt().coerceAtLeast(1)
        w.setAttributes(attrs)
    }

    private suspend fun task() = withContext(Dispatchers.IO) {
        AtmsHelper.findRunningTask(targetPackage)
    }

    private suspend fun move(stack: Int, display: Int) = withContext(Dispatchers.IO) {
        AtmsHelper.moveTaskToDisplay(stack, display)
    }

    // am 返回成功时仍可能复用其他屏幕上的任务。
    private suspend fun placeApp(id: Int): Boolean {
        repeat(4) { attempt ->
            val current = task()
            if (current?.displayId == id && current.visible) return true
            if (current == null || (current.displayId == id && attempt > 0) ||
                (current.displayId != id && !move(current.stackId, id))
            ) {
                val component = context.packageManager.getLaunchIntentForPackage(targetPackage)?.component
                if (component != null) {
                    val result = withContext(Dispatchers.IO) {
                        ShellUtils.exec("am start --display $id -n '${component.flattenToShortString()}'")
                    }
                    if (!result.isSuccess || "Error" in result.output) Log.w(TAG, result.output)
                }
            }
            delay(1000L + attempt * 500L)
            if (task()?.let { it.displayId == id && it.visible } == true) return true
        }
        return false
    }

    @Suppress("DEPRECATION")
    private fun hasTargetTask() = activityManager.getRunningTasks(16).any {
        it.baseActivity?.packageName == targetPackage || it.topActivity?.packageName == targetPackage
    }

    private suspend fun monitorTask(id: Int) {
        val recoveryDeadline = SystemClock.elapsedRealtime() + 30_000
        var recoveries = 0
        while (true) {
            delay(3_000)
            if (!hasTargetTask() && task() == null) {
                check(SystemClock.elapsedRealtime() < recoveryDeadline && recoveries++ < 2 && placeApp(id)) {
                    "Projected task lost"
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        releaseVirtualDisplay()
    }
}
