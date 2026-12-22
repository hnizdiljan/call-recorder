package cz.hnizdil.callrecorder.recording

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.SummaryDao
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.data.sameNumber
import cz.hnizdil.callrecorder.settings.AppSettings
import cz.hnizdil.callrecorder.ui.callerName
import cz.hnizdil.callrecorder.ui.dayLabel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.first

/** Co si připomenout, než uživatel hovor zvedne. */
data class LastTime(val who: String, val topic: String, val tasks: List<String>)

/** Karta volajícího se nikdy neukazuje při zapnutém zámku aplikace (mohla by prozradit obsah hovorů). */
fun shouldShowCallerCard(settings: AppSettings, phoneLocked: Boolean): Boolean =
    settings.callerCard && !settings.locked && (!phoneLocked || settings.callerCardWhenLocked)

private const val MAX_TASKS = 3

/** Poslední shrnutý hovor s volajícím a nesplněné sliby. Null, když není co říct nebo je kontakt soukromý. */
suspend fun lastTime(caller: Caller, calls: CallDao, summaries: SummaryDao, today: LocalDate, zone: ZoneId): LastTime? {
    val number = caller.number ?: return null
    val theirs = calls.people().filter { call ->
        call.phoneNumber?.let { sameNumber(it, number) } == true || (caller.name != null && call.contactName == caller.name)
    }
    if (theirs.any { it.localOnly }) return null
    val titles = summaries.observeTitles().first().associate { it.callId to it.title }
    val last = theirs.firstOrNull { it.id in titles } ?: return null
    val who = callerName(caller.name, number)
    val ids = theirs.mapTo(mutableSetOf()) { it.id }
    val tasks = summaries.observeOpenTasks().first().filter { it.task.callId in ids }.take(MAX_TASKS)
        .map { (if (it.task.owner == TaskOwner.OTHER) who else "Vy") + ": " + it.task.text }
    val day = dayLabel(Instant.ofEpochMilli(last.startedAt).atZone(zone).toLocalDate(), today).lowercase()
    return LastTime(who, "Naposledy $day: ${titles[last.id]}", tasks)
}

/** Karta přes obrazovku zvonícího telefonu. Volat jen z hlavního vlákna. */
class CallerCard(private val service: AccessibilityService) {
    private val windows = service.getSystemService(WindowManager::class.java)
    private var shown: View? = null

    val isPhoneLocked: Boolean get() = service.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    fun show(last: LastTime) {
        hide()
        val view = build(last)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // Zvednout i odmítnout hovor musí jít dál, karta bere jen dotyky na sebe.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.CENTER; title = "Kdo volá" }
        windows.addView(view, params)
        shown = view
    }

    fun hide() {
        shown?.let { runCatching { windows.removeView(it) } }
        shown = null
    }

    private fun build(last: LastTime): View {
        val dark = service.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val ink = if (dark) 0xFFECECEA.toInt() else 0xFF1B1B1A.toInt()
        val quiet = if (dark) 0xFFABABA7.toInt() else 0xFF656561.toInt()
        fun dp(value: Int) = (value * service.resources.displayMetrics.density).toInt()
        fun line(text: String, size: Float, color: Int, lines: Int) = TextView(service).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(color)
            maxLines = lines
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, dp(2))
        }
        val card = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(if (dark) 0xFF252626.toInt() else 0xFFFFFFFF.toInt())
                setStroke(dp(1), if (dark) 0xFF4A4B4B.toInt() else 0xFFD5D5D1.toInt())
            }
            addView(line(last.who, 17f, ink, 1))
            addView(line(last.topic, 16f, ink, 3))
            last.tasks.forEach { addView(line(it, 14f, quiet, 2)) }
            contentDescription = (listOf(last.who, last.topic) + last.tasks).joinToString(". ")
            setOnClickListener { hide() }
            // Čtečka jinak řekne jen „aktivujete dvojitým klepnutím“.
            setAccessibilityDelegate(object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, "Zavřít"))
                }
            })
        }
        return LinearLayout(service).apply {
            setPadding(dp(16), 0, dp(16), 0)
            addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }
}
