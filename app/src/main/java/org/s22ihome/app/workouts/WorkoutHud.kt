package org.s22ihome.app.workouts

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.nettarion.hyperborea.core.AppLogger
import com.nettarion.hyperborea.core.orchestration.Orchestrator
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.s22ihome.workouts.PlayerState
import org.s22ihome.workouts.PlayerStatus
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Small floating panel showing the running workout — target vs actual watts, time left in the
 * step, what's next — with Easier / Harder / Skip / Stop. Floats over Netflix, YouTube, etc.
 * alongside Hyperborea's own metrics bar. Plain Views (not Compose) so it can live in a
 * WindowManager overlay from the service, the same way Hyperborea's overlay does.
 */
@Singleton
class WorkoutHud @Inject constructor(
    @ApplicationContext private val context: Context,
    private val controller: WorkoutController,
    private val orchestrator: Orchestrator,
    private val scope: CoroutineScope,
    private val logger: AppLogger,
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val prefs = context.getSharedPreferences("workout_hud", Context.MODE_PRIVATE)
    private var root: LinearLayout? = null
    private lateinit var title: TextView
    private lateinit var big: TextView
    private lateinit var detail: TextView
    private var job: Job? = null

    fun start() {
        if (job != null) return
        job = scope.launch(Dispatchers.Main) {
            combine(controller.state, orchestrator.exerciseData) { s, data -> s to data?.power }
                .collect { (s, power) -> if (s == null) hide() else { show(); render(s, power) } }
        }
    }

    private fun show() {
        if (root != null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) {
            logger.w(TAG, "No overlay permission — workout panel hidden")
            return
        }
        val pad = dp(12)
        title = text(15f, Color.parseColor("#B0B8C4"))
        big = text(34f, Color.WHITE).apply { setTypeface(typeface, android.graphics.Typeface.BOLD) }
        detail = text(16f, Color.parseColor("#D0D6DE"))
        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button("−5%") { controller.easier() })
            addView(button("+5%") { controller.harder() })
            addView(button("Skip") { controller.skipStep() })
            addView(button("Stop") { controller.stop() })
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(Color.parseColor("#E6141A22")) }
            addView(title); addView(big); addView(detail); addView(buttons)
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_SYSTEM_ALERT,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("x", dp(1500))
            y = prefs.getInt("y", dp(140))
        }
        makeDraggable(panel, params)
        try {
            wm.addView(panel, params)
            root = panel
        } catch (e: Exception) {
            logger.e(TAG, "Couldn't show workout panel", e)
        }
    }

    private fun hide() {
        root?.let { runCatching { wm.removeView(it) } }
        root = null
    }

    private fun render(s: PlayerState, power: Int?) {
        if (root == null) return
        title.text = "${s.workoutName} · ${s.stepIndex + 1}/${s.stepCount}" +
            (if (s.intensityPercent != 100) " · ${s.intensityPercent}%" else "")
        big.text = when (s.status) {
            PlayerStatus.READY -> "Pedal to start"
            PlayerStatus.FINISHED -> "Done ✓"
            else -> {
                val target = s.targetWatts?.let { "$it W" } ?: "Free ride"
                "$target  ${clock(s.stepRemainingSeconds)}"
            }
        }
        val parts = mutableListOf<String>()
        power?.let { parts += "now $it W" }
        s.cadence?.let { parts += "aim $it rpm" }
        if (s.status == PlayerStatus.PAUSED) parts += "paused — pedal to resume"
        s.nextTargetWatts?.let { parts += "next $it W" }
        parts += "${clock(s.totalRemainingSeconds)} left"
        detail.text = parts.joinToString(" · ")
        if (s.status == PlayerStatus.FINISHED) root?.postDelayed({ controller.dismiss() }, 8000)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeDraggable(view: View, params: WindowManager.LayoutParams) {
        var startX = 0; var startY = 0; var touchX = 0f; var touchY = 0f
        view.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { startX = params.x; startY = params.y; touchX = e.rawX; touchY = e.rawY; false }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (e.rawX - touchX).toInt()
                    params.y = startY + (e.rawY - touchY).toInt()
                    runCatching { wm.updateViewLayout(v, params) }
                    true
                }
                MotionEvent.ACTION_UP -> { prefs.edit().putInt("x", params.x).putInt("y", params.y).apply(); false }
                else -> false
            }
        }
    }

    private fun text(sp: Float, color: Int) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
    }

    private fun button(label: String, onClick: () -> Unit) = Button(context).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).toInt()

    private fun clock(seconds: Int) = "%d:%02d".format(seconds / 60, seconds % 60)

    private companion object { const val TAG = "Hyperborea.WorkoutHud" }
}
