package cz.hnizdil.callrecorder.ui.components

import android.content.pm.PackageManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.core.graphics.drawable.toBitmap
import cz.hnizdil.callrecorder.recording.AppCalls

private class Loaded(val icon: ImageBitmap?)

/** Jen z hlavního vlákna, jako každé skládání obrazovky. */
private val icons = HashMap<Pair<String, Int>, Loaded>()

/**
 * Ikona aplikace, přes kterou hovor šel, tak jak je v telefonu nainstalovaná; loga aplikace nepřibaluje.
 * Odinstalovanou aplikaci zastoupí obecná ikona hovoru.
 */
@Composable
fun AppIcon(app: String, size: Dp, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val pixels = with(LocalDensity.current) { size.roundToPx() }
    val icon: ImageBitmap? = remember(app, pixels) {
        // Aplikací pro volání je pár; ikona se načte jednou, ne při každém návratu řádku při rolování.
        icons.getOrPut(app to pixels) {
            try {
                Loaded(context.packageManager.getApplicationIcon(app).toBitmap(pixels, pixels).asImageBitmap())
            } catch (e: PackageManager.NameNotFoundException) {
                Loaded(null)
            }
        }.icon
    }
    val label = AppCalls.label(app)
    if (icon != null) {
        Image(icon, label, modifier.size(size))
    } else {
        Icon(AppIcons.Phone, label, modifier.size(size), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
