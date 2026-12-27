package io.relay.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import io.relay.app.R
import io.relay.app.core.ConnectionState
import io.relay.app.ui.theme.LocalGlass
import io.relay.app.ui.theme.glassPanel

/** Whether a name and its control no longer fit beside each other: a small screen, or large text. */
@Composable
internal fun narrow(): Boolean =
    LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale <= 320f

/** Keeps a dialog off the sides of a small screen, which Android's own width does not. */
@Composable
internal fun Modifier.offTheEdges(): Modifier = widthIn(max = (LocalConfiguration.current.screenWidthDp - 32).dp)

/** An address, a port, a rule or a log line: read from the left in every language. */
@Composable
internal fun technical(style: TextStyle = MaterialTheme.typography.bodySmall): TextStyle =
    style.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr)

/** A full-screen page: how to go back, its name, the state sharing is in, and what is on it. */
@Composable
internal fun PageFrame(
    title: String,
    state: ConnectionState,
    onBack: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    // At large text the top would take half of a small screen, so there it scrolls away.
    val moves = narrow()
    Box(
        modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
            if (!moves) PageTop(title, state, onBack)
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            ) {
                if (moves) PageTop(title, state, onBack)
                Column(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun PageTop(title: String, state: ConnectionState, onBack: () -> Unit) {
    val glass = LocalGlass.current
    val focus = remember { FocusRequester() }
    // Once for each time the page is opened, not again when the phone is turned.
    var said by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!said) runCatching { focus.requestFocus() }
        said = true
    }
    Column(Modifier.padding(start = 4.dp, end = 24.dp, top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconAction(R.drawable.ic_back, stringResource(R.string.settings_back), onClick = onBack)
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = glass.textPrimary,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp)
                    .focusRequester(focus)
                    .focusable()
                    .semantics { heading() },
            )
            if (!narrow()) StateWord(state)
        }
        if (narrow()) Box(Modifier.padding(start = 20.dp, bottom = 8.dp)) { StateWord(state) }
    }
}

/** A picture that is a button, and says what it does to whoever cannot see it. */
@Composable
internal fun IconAction(icon: Int, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), contentDescription = label, tint = LocalGlass.current.textSecondary)
    }
}

/** What belongs together on a page. */
@Composable
internal fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().glassPanel(radius = 16.dp).padding(vertical = 4.dp),
        content = content,
    )
}

@Composable
internal fun Line() {
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp).background(LocalGlass.current.stroke),
    )
}

@Composable
private fun Name(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = LocalGlass.current.textPrimary)
}

/** The technical name, then what the option is for. */
@Composable
private fun Explanation(term: String?, hint: String?) {
    val glass = LocalGlass.current
    if (term != null) Text(term, style = MaterialTheme.typography.labelSmall, color = glass.textTertiary)
    if (hint == null) return
    Spacer(Modifier.height(4.dp))
    Text(hint, style = MaterialTheme.typography.bodySmall, color = glass.textSecondary)
}

/** What an option is while nobody has touched it, and the way back there. */
internal class Default(val text: String, val changed: Boolean, val reset: () -> Unit)

@Composable
private fun DefaultLine(name: String, default: Default) {
    // The height of Reset, there or not, so that using an option does not move the next one.
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.setting_default, default.text),
            style = MaterialTheme.typography.labelSmall,
            color = LocalGlass.current.textTertiary,
            modifier = Modifier.weight(1f),
        )
        if (default.changed) {
            val named = stringResource(R.string.setting_reset_named, name)
            QuietAction(
                stringResource(R.string.setting_reset),
                Modifier.semantics { contentDescription = named },
                onClick = default.reset,
            )
        }
    }
}

/**
 * Something that is on or off. The switch, its name and its explanation are one item to a
 * screen reader. [status] is what it does right now, when that is known.
 */
@Composable
internal fun SwitchOption(
    name: String,
    hint: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    default: Default,
    term: String? = null,
    status: String? = null,
) {
    val glass = LocalGlass.current
    val switch = @Composable {
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = glass.onAccent,
                checkedTrackColor = glass.accent,
                uncheckedThumbColor = glass.textSecondary,
                uncheckedTrackColor = Color.Transparent,
                uncheckedBorderColor = glass.textTertiary,
            ),
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(start = 16.dp, end = 16.dp, top = 12.dp),
    ) {
        if (narrow()) {
            Name(name)
            Box(Modifier.padding(vertical = 8.dp)) { switch() }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Name(name, Modifier.weight(1f))
                switch()
            }
        }
        Explanation(term, hint)
        if (status != null) Status(status)
    }
    DefaultLine(name, default)
}

/** What is true right now, said again when it changes. */
@Composable
internal fun Status(text: String, color: Color = LocalGlass.current.textPrimary) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        modifier = Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** One of two to five things. */
@Composable
internal fun <T> ChoiceOption(
    name: String,
    hint: String,
    choices: List<Pair<T, String>>,
    chosen: T,
    onChoose: (T) -> Unit,
    default: Default,
    term: String? = null,
    status: String? = null,
) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
        Name(name)
        Explanation(term, hint)
        if (status != null) Status(status)
        FlowRow(
            modifier = Modifier.padding(top = 4.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            choices.forEach { (value, label) -> Chip(label, selected = value == chosen) { onChoose(value) } }
        }
    }
    DefaultLine(name, default)
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    val glass = LocalGlass.current
    val shape = RoundedCornerShape(999.dp)
    // The target is 48dp high and the pill inside it is not, or a row of them is all pill.
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = if (selected) glass.textPrimary else glass.textSecondary,
            modifier = Modifier
                .clip(shape)
                .background(if (selected) glass.accentSubtle else Color.Transparent)
                .border(1.dp, if (selected) glass.accent else glass.stroke, shape)
                .padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}

/** Something to type. It is checked while it is typed; [error] says what is accepted instead. */
@Composable
internal fun FieldOption(
    name: String,
    /** Null only when the panel says it above, for several of these at once. */
    hint: String?,
    value: String,
    onChange: (String) -> Unit,
    default: Default,
    error: String?,
    term: String? = null,
    placeholder: String = "",
    unit: String? = null,
    keyboard: KeyboardType = KeyboardType.Uri,
    below: @Composable ColumnScope.() -> Unit = {},
) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
        Name(name)
        Explanation(term, hint)
        Row(
            modifier = Modifier.padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Field(name, value, onChange, Modifier.weight(1f), error, placeholder, keyboard)
            if (unit != null) {
                Text(unit, style = MaterialTheme.typography.bodySmall, color = LocalGlass.current.textSecondary)
            }
        }
        if (error != null) Status(error, LocalGlass.current.error)
        below()
    }
    DefaultLine(name, default)
}

@Composable
internal fun Field(
    name: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    error: String? = null,
    placeholder: String = "",
    keyboard: KeyboardType = KeyboardType.Uri,
) {
    val glass = LocalGlass.current
    val touched = remember { MutableInteractionSource() }
    val focused by touched.collectIsFocusedAsState()
    val shape = RoundedCornerShape(12.dp)
    val style = technical(MaterialTheme.typography.bodyMedium)
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = style.copy(color = glass.textPrimary),
        cursorBrush = SolidColor(glass.accent),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        interactionSource = touched,
        modifier = modifier.semantics {
            contentDescription = name
            if (error != null) error(error)
        },
        decorationBox = { field ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(shape)
                    .background(glass.fill)
                    .border(
                        1.dp,
                        when {
                            error != null -> glass.error
                            focused -> glass.accent
                            else -> glass.textTertiary
                        },
                        shape,
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) Text(placeholder, style = style, color = glass.textTertiary)
                field()
            }
        },
    )
}

/**
 * A row that leads somewhere or does something. [value] is what it is now; without [onClick]
 * it only says that. [note] is why it cannot be used, for a row that is not [enabled].
 */
@Composable
internal fun LinkOption(
    name: String,
    hint: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    note: String? = null,
    value: String? = null,
    onClick: (() -> Unit)?,
) {
    val glass = LocalGlass.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Column(Modifier.alpha(if (enabled) 1f else 0.5f)) {
                Name(name)
                Explanation(null, hint)
            }
            if (value != null) Status(value)
            if (!enabled && note != null) Status(note)
        }
        if (onClick != null) {
            Icon(
                painterResource(R.drawable.ic_chevron),
                contentDescription = null,
                tint = glass.textTertiary,
                modifier = Modifier.alpha(if (enabled) 1f else 0.5f),
            )
        }
    }
}

/** A fact with its name. The fact moves under the name when there is no room beside it. */
@Composable
internal fun FactRow(name: String, value: String) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Name(name, Modifier.padding(end = 12.dp))
        Text(value, style = technical(MaterialTheme.typography.bodyMedium), color = LocalGlass.current.textSecondary)
    }
}

/** At the foot of a page of options, and it asks first. */
@Composable
internal fun ResetPage(onReset: () -> Unit) {
    val glass = LocalGlass.current
    var asking by rememberSaveable { mutableStateOf(false) }
    QuietAction(stringResource(R.string.setting_reset_page), Modifier.padding(start = 12.dp)) { asking = true }
    if (!asking) return
    AlertDialog(
        onDismissRequest = { asking = false },
        modifier = Modifier.offTheEdges(),
        containerColor = glass.backgroundGradientTop,
        titleContentColor = glass.textPrimary,
        textContentColor = glass.textSecondary,
        title = { Text(stringResource(R.string.setting_reset_page)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(stringResource(R.string.setting_reset_page_ask)) } },
        confirmButton = {
            TextButton(onClick = { asking = false; onReset() }) {
                Text(stringResource(R.string.setting_reset), color = glass.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = { asking = false }) {
                Text(stringResource(R.string.phone_start_cancel), color = glass.textSecondary)
            }
        },
    )
}
