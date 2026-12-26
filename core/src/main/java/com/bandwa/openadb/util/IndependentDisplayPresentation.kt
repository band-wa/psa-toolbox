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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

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

        const val MIN_DPI = 100
        const val MAX_DPI = 480
        var densityOverride: Int? = null

        private var activePresentation: IndependentDisplayPresentation? = null

        val isActive: Boolean get() = activePresentation != null

        fun dismissActive() {
            activePresentation?.dismiss()
            activePresentation = null
        }

        fun applyAdjustments() {
            activePresentation?.applyWindowLayout()
            activePresentation?.applyDensity()
        }

        fun loadFromPrefs(context: android.content.Context) {
            val prefs = context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
            offsetX = prefs.getFloat(KEY_OFFSET_X, 0f)
            offsetY = prefs.getFloat(KEY_OFFSET_Y, 0f)
            scale = prefs.getFloat(KEY_SCALE, 1.0f)
            densityOverride = prefs.getInt(KEY_DPI, 0).takeIf { it in MIN_DPI..MAX_DPI }
        }

        fun saveToPrefs(context: android.content.Context) {
            val prefs = context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
            prefs.edit()
                .putFloat(KEY_OFFSET_X, offsetX)
                .putFloat(KEY_OFFSET_Y, offsetY)
                .putFloat(KEY_SCALE, scale)
                .putInt(KEY_DPI, densityOverride ?: 0)
                .apply()
        }

        private const val PREFS_NAME = "MyPrefs"
        private const val KEY_OFFSET_X = "indie_offset_x"
        private const val KEY_OFFSET_Y = "indie_offset_y"
        private const val KEY_SCALE = "indie_scale"
        private const val KEY_DPI = "indie_dpi"
    }

    private var virtualDisplay: VirtualDisplay? = null
    private lateinit var surfaceView: SurfaceView
    private var displayWidth: Int = 0
    private var displayHeight: Int = 0
    private var displayDensity: Int = 0
    private var appliedDensity = 0

    private var session: Job? = null
    private var mirror: VirtualDisplay? = null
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

    private fun setupSurfaceView() {
        // 固定渲染缓冲区，窗口缩放只改变仪表上的画面大小。
        surfaceView.holder.setFixedSize(displayWidth, displayHeight)
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                createVirtualDisplay(holder.surface)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                releaseVirtualDisplay()
            }
        })
    }

    private fun applyDensity() {
        val vd = virtualDisplay ?: return
        val dpi = densityOverride ?: displayDensity
        if (dpi == appliedDensity) return
        try {
            vd.resize(displayWidth, displayHeight, dpi)
            appliedDensity = dpi
        } catch (e: RuntimeException) {
            Log.e(TAG, "Failed to set density to $dpi", e)
            Toast.makeText(context, "调整 DPI 失败，请重新启动独立投屏", Toast.LENGTH_SHORT).show()
        }
    }

    private fun createVirtualDisplay(surface: Surface) {
        releaseVirtualDisplay()
        session = CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                val dm = context.getSystemService(DisplayManager::class.java)
                appliedDensity = densityOverride ?: displayDensity
                val vd = checkNotNull(dm.createVirtualDisplay(
                    VIRTUAL_DISPLAY_NAME, displayWidth, displayHeight, appliedDensity, surface,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
                ))
                virtualDisplay = vd
                val id = vd.display.displayId
                check(placeApp(id)) { "Target did not appear on display $id" }
                activePresentation = this@IndependentDisplayPresentation
                applyAdjustments()
                Toast.makeText(context, "独立投屏已启动", Toast.LENGTH_SHORT).show()
                Log.i(TAG, "$targetPackage ready on display $id")
                followForeground(vd, surface)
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
        mirror?.release()
        mirror = null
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
    private fun foreground() = activityManager.getRunningTasks(1).firstOrNull()?.topActivity?.packageName

    @Suppress("DEPRECATION")
    private fun hasTargetTask() = activityManager.getRunningTasks(16).any {
        it.baseActivity?.packageName == targetPackage || it.topActivity?.packageName == targetPackage
    }

    // Android 9 可能将桌面请求交给副屏原任务，启动页跳转也会改变焦点。
    private suspend fun followForeground(vd: VirtualDisplay, surface: Surface) = coroutineScope {
        val requested = AtomicBoolean()
        val uid = context.packageManager.getApplicationInfo(targetPackage, 0).uid
        val process = ProcessBuilder(
            "logcat", "-b", "system", "-v", "raw", "-T", "1",
            "-e", "START .*android.intent.category.LAUNCHER.*cmp=${targetPackage.replace(".", "[.]")}/",
            "ActivityManager:I", "*:S"
        ).start()
        val reader = launch(Dispatchers.IO) {
            process.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (!isActive) break
                    if (AtmsHelper.isExternalLaunch(line, targetPackage, uid)) requested.set(true)
                }
            }
        }
        try {
            monitorTask(vd, surface, requested)
        } finally {
            reader.cancel()
            process.destroy()
        }
    }

    private suspend fun monitorTask(vd: VirtualDisplay, surface: Surface, requested: AtomicBoolean) {
        val id = vd.display.displayId
        val recoveryDeadline = SystemClock.elapsedRealtime() + 30_000
        var ticks = 0
        var recoveries = 0
        while (true) {
            delay(if (mirror == null) 200 else 100)
            val open = requested.getAndSet(false)
            if (mirror != null && foreground() != targetPackage) {
                mirror?.release()
                mirror = null
                vd.surface = surface
                if (task() == null) {
                    check(SystemClock.elapsedRealtime() < recoveryDeadline && recoveries++ < 2) { "Task exited" }
                }
                check(placeApp(id)) { "Could not return task to instrument display" }
            } else if (mirror == null && open) {
                delay(150)
                if (foreground() != targetPackage) continue
                val current = task() ?: continue
                if (current.displayId != 0 && (current.displayId != id || !move(current.stackId, 0))) continue
                if (task()?.let { it.displayId == 0 && it.visible } != true || foreground() != targetPackage) {
                    check(placeApp(id))
                    continue
                }
                // 仅在主屏操作目标应用期间镜像。
                vd.surface = null
                mirror = checkNotNull(context.getSystemService(DisplayManager::class.java).createVirtualDisplay(
                    "Projection", displayWidth, displayHeight, displayDensity, surface,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR
                ))
                Log.i(TAG, "Operating $targetPackage on main display")
            } else if (mirror == null && ++ticks % 15 == 0 && !hasTargetTask() && task() == null) {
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
