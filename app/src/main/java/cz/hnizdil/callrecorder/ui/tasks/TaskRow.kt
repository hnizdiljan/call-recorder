package cz.hnizdil.callrecorder.ui.tasks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.dueLabel
import java.time.LocalDate

/** Dnešek, který se po návratu do aplikace obnoví, ať přes noc nezestárne „zítra“. */
@Composable
fun rememberToday(): LocalDate {
    var today by remember { mutableStateOf(LocalDate.now()) }
    LifecycleResumeEffect(Unit) {
        val now = LocalDate.now()
        if (now != today) today = now
        onPauseOrDispose {}
    }
    return today
}

/** Úkol s odškrtnutím; [context] doplňuje, čí je nebo ze kterého hovoru. */
@Composable
fun TaskRow(
    task: TaskEntity, context: String?, today: LocalDate, modifier: Modifier = Modifier,
    onDone: (Boolean) -> Unit, onCalendar: () -> Unit, onClick: (() -> Unit)? = null,
) {
    val overdue = !task.done && task.due != null && LocalDate.parse(task.due) < today
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Box(
            Modifier.size(48.dp).clip(MaterialTheme.shapes.medium)
                .toggleable(task.done, role = Role.Checkbox, onValueChange = onDone).semantics { contentDescription = "Hotovo: ${task.text}" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(if (task.done) AppIcons.SquareDone else AppIcons.Square, null, tint = if (task.done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        }
        Column(Modifier.weight(1f).padding(top = 12.dp, bottom = 10.dp, end = 12.dp)) {
            Text(
                task.text, style = MaterialTheme.typography.titleMedium, color = if (task.done) quiet else Color.Unspecified,
                textDecoration = if (task.done) TextDecoration.LineThrough else null,
            )
            val due = dueLabel(task.due, today, task.time)
            if (context != null || due != null) Text(
                buildAnnotatedString {
                    append(context.orEmpty())
                    if (context != null && due != null) append(", ")
                    if (due != null) if (overdue) withStyle(SpanStyle(MaterialTheme.colorScheme.error)) { append(due) } else append(due)
                },
                style = MaterialTheme.typography.bodyMedium, color = quiet,
            )
        }
        if (!task.done && task.due != null && !overdue) {
            IconButton(onCalendar) { Icon(AppIcons.CalendarAdd, "Přidat do kalendáře: ${task.text}", Modifier.size(22.dp), tint = quiet) }
        }
    }
}
