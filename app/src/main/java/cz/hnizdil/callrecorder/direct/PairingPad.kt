package cz.hnizdil.callrecorder.direct

import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import cz.hnizdil.callrecorder.i18n.tr

private const val CODE_LENGTH = 6
private const val ERASE = "⌫"

/**
 * Číselnice nad nastavením telefonu. Okno s párovacím kódem se při odchodu z nastavení zavře, takhle zůstane otevřené
 * a kód je pod číselnicí vidět; klávesnice telefonu by ho zakryla. Volat jen z hlavního vlákna.
 */
class PairingPad(private val context: Context, private val onCode: (String) -> Unit, private val onCancel: () -> Unit) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private var code = ""
    internal var shown: View? = null
        private set

    fun show() {
        hide()
        code = ""
        val view = build()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // Nastavení pod číselnicí musí jít dál ovládat.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP; title = tr("Párovací kód") }
        windows.addView(view, params)
        shown = view
    }

    fun hide() {
        shown?.let { runCatching { windows.removeView(it) } }
        shown = null
    }

    private fun build(): View {
        val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val ink = if (dark) 0xFFECECEA.toInt() else 0xFF1B1B1A.toInt()
        val line = if (dark) 0xFF4A4B4B.toInt() else 0xFFD5D5D1.toInt()
        fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
        fun box(color: Int, radius: Int) = GradientDrawable().apply { cornerRadius = dp(radius).toFloat(); setColor(color); setStroke(dp(1), line) }
        fun label(text: String, size: Float) = TextView(context).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(ink)
            gravity = Gravity.CENTER
        }
        fun row(views: List<View>, height: Int) = LinearLayout(context).apply {
            views.forEach { addView(it, LinearLayout.LayoutParams(0, dp(height), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }) }
        }

        val digits = List(CODE_LENGTH) { label("", 24f).apply { background = box(0, 8) } }
        fun update(next: String) {
            code = next
            digits.forEachIndexed { i, view -> view.text = code.getOrNull(i)?.toString().orEmpty() }
            if (code.length == CODE_LENGTH) { hide(); onCode(code) }
        }
        fun key(text: String, description: String = text, onClick: () -> Unit) = label(text, 24f).apply {
            background = box(if (dark) 0xFF363737.toInt() else 0xFFF1F1EF.toInt(), 12)
            contentDescription = description
            setOnClickListener { onClick() }
        }
        fun digit(value: Int) = key("$value") { update(code + value) }

        val keys = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(row(digits, 48))
            (1..9).chunked(3).forEach { addView(row(it.map(::digit), 52)) }
            addView(row(listOf(View(context), digit(0), key(ERASE, tr("Smazat číslici")) { update(code.dropLast(1)) }), 52))
        }
        fun action(text: String, onClick: (TextView) -> Unit) = label(text, 16f).apply {
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { onClick(this) }
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = box(if (dark) 0xFF252626.toInt() else 0xFFFFFFFF.toInt(), 16)
            addView(
                LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(label(tr("Opište kód z okna níž"), 17f).apply { gravity = Gravity.START }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    // Na malém displeji nebo naležato číslice okno s kódem zakryjí.
                    addView(action(tr("Schovat")) { button ->
                        val hidden = keys.visibility == View.GONE
                        keys.visibility = if (hidden) View.VISIBLE else View.GONE
                        button.text = if (hidden) tr("Schovat") else tr("Ukázat")
                    })
                    addView(action(tr("Zrušit")) { hide(); onCancel() })
                },
            )
            addView(keys)
        }
        return LinearLayout(context).apply {
            setPadding(dp(8), dp(4), dp(8), 0)
            addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }
}
