package cz.hnizdil.callrecorder.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.hnizdil.callrecorder.i18n.tr

/** Horní lišta; s [onBack] má šipku zpět. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppBar(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) = TopAppBar(
    expandedHeight = with(LocalDensity.current) { maxOf(64.dp, 46.sp.toDp() + 12.dp) },
    title = {
        val style = if (onBack == null) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.titleLarge
        // Lišta odsazuje nadpis o 16 dp, obsah stránky začíná na EDGE.
        Text(title, if (onBack == null) Modifier.padding(start = EDGE - 16.dp) else Modifier, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis,
            autoSize = TextAutoSize.StepBased(minFontSize = 16.sp, maxFontSize = style.fontSize))
    },
    navigationIcon = { if (onBack != null) BackButton(onBack) },
    actions = actions,
)

@Composable
fun BackButton(onBack: () -> Unit) = IconButton(onBack) { Icon(AppIcons.ArrowLeft, tr("Zpět")) }

/** Stránka nastavení: lišta a posouvací obsah. */
@Composable
fun FormPage(title: String, onBack: (() -> Unit)?, undo: Undo? = null, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(topBar = { AppBar(title, onBack) }, snackbarHost = { undo?.let { SnackbarHost(it.host) } }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
            content = content,
        )
    }
}

/** Nadpis skupiny: tichý popisek, nebo se [strong] výrazný nadpis části stránky. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, strong: Boolean = false) = Text(
    text, modifier.padding(start = EDGE, end = EDGE, top = 18.dp, bottom = 4.dp).semantics { heading() },
    style = if (strong) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
    color = if (strong) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
)

/** Okraj obsahu od kraje displeje. */
val EDGE = 20.dp

/** Šedá karta; [selected] ji orámuje. */
@Composable
fun Panel(modifier: Modifier = Modifier, selected: Boolean = false, content: @Composable ColumnScope.() -> Unit) = Surface(
    modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 5.dp), shape = MaterialTheme.shapes.large,
    color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface,
    border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
) { Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), content = content) }

/** Zaoblený přepínací štítek nad seznamem; vybraný má fajfku, ať ho nerozliší jen barva. */
@Composable
fun Pill(text: String, checked: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        checked = checked, onCheckedChange = { onClick() }, shape = RoundedCornerShape(18.dp),
        color = if (checked) scheme.primary else scheme.surfaceContainer,
        contentColor = if (checked) scheme.onPrimary else scheme.onSurfaceVariant,
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            // Nižší než řádek textu, takže štítek výšku nemění.
            if (checked) Icon(AppIcons.Check, null, Modifier.padding(end = 6.dp).size(16.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Stav v zaobleném štítku. */
@Composable
fun Badge(text: String) = Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
    Text(text, Modifier.padding(horizontal = 12.dp, vertical = 5.dp), style = MaterialTheme.typography.bodyMedium)
}

/** Akce jako zvýrazněný text zarovnaný ke kraji. */
@Composable
fun ActionText(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) = Text(
    text, modifier.clip(MaterialTheme.shapes.small).clickable(enabled, role = Role.Button, onClick = onClick).minimumInteractiveComponentSize().wrapContentWidth(Alignment.End),
    style = MaterialTheme.typography.bodyMedium, color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
)

/** Vysvětlení k volbě nebo části stránky. */
@Composable
fun Explanation(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier.padding(horizontal = EDGE, vertical = 4.dp),
    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
)

/** Řádek nastavení: co to je a jak je to teď nastavené. */
@Composable
fun SettingRow(
    title: String, value: String?, modifier: Modifier = Modifier, icon: ImageVector? = null,
    onClick: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = 60.dp).padding(horizontal = EDGE, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null)
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        } else if (onClick != null && icon == null) {
            Icon(AppIcons.Chevron, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Volba ano/ne; přepíná se klepnutím na celý řádek. */
@Composable
fun SwitchRow(title: String, explanation: String?, checked: Boolean, onChange: (Boolean) -> Unit) = SettingRow(
    title, explanation, Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange),
    trailing = { Switch(checked, onCheckedChange = null) },
)

/** Problém s jednou nabídnutou akcí. */
@Composable
fun ProblemCard(text: String, action: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick, modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 5.dp),
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.Warning, null)
            Text(text, Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.bodyMedium)
            Text(action, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Nabídka funkce, kterou uživatel nepoužívá; [onHide] ji schová natrvalo. */
@Composable
fun TipCard(title: String, text: String, action: String, onHide: () -> Unit, onClick: () -> Unit) = Panel {
    Text(title, style = MaterialTheme.typography.titleMedium)
    Text(text, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
        TextButton(onHide) { Text(tr("Už nezobrazovat")) }
        TextButton(onClick) { Text(action) }
    }
}

/** Prázdná obrazovka: co tu bude a jak se to sem dostane. */
@Composable
fun EmptyState(icon: ImageVector, title: String, text: String, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 72.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.outline)
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
fun TimeCode(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Text(text, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = color)

@Composable
fun Initials(name: String) {
    val words = name.split(' ').filter { it.firstOrNull()?.isLetter() == true }
    val letters = listOfNotNull(words.firstOrNull(), words.lastOrNull()?.takeIf { words.size > 1 })
        .joinToString("") { it.first().uppercase() }
    val warm = name.firstOrNull()?.code?.mod(5) == 4
    val scheme = MaterialTheme.colorScheme
    Surface(Modifier.size(44.dp), shape = CircleShape,
        color = if (warm) scheme.primaryContainer else scheme.surfaceContainerHighest,
        contentColor = if (warm) scheme.onPrimaryContainer else scheme.onSurface) {
        Box(contentAlignment = Alignment.Center) {
            if (letters.isEmpty()) Icon(AppIcons.Phone, null, Modifier.size(20.dp))
            else Text(letters, style = MaterialTheme.typography.titleSmall)
        }
    }
}
