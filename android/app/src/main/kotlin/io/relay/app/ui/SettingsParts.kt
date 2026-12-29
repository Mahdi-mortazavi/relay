package io.relay.app.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.Layout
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.relay.app.R
import io.relay.app.core.ConnectionState
import io.relay.app.ui.theme.LocalColors

/**
 * Whether less than fifteen letters' heights fit across the content: large text, above all on a
 * small screen. Then what stands beside something goes under it, and nothing stays in place while
 * the rest scrolls, because it would cover a third of the screen. A wide screen gives no more room
 * than the main screen's column takes of it.
 */
@Composable
internal fun crowded(): Boolean =
    (minOf(LocalConfiguration.current.screenWidthDp, HomeWidth) - 48) / LocalDensity.current.fontScale < 15 * 16f

/** Keeps a dialog off the sides of a small screen, which Android's own width does not. */
@Composable
internal fun Modifier.offTheEdges(): Modifier = widthIn(max = (LocalConfiguration.current.screenWidthDp - 32).dp)

/** An address, a port, a rule or a log line: read from the left in every language. */
@Composable
internal fun technical(style: TextStyle = MaterialTheme.typography.bodySmall): TextStyle =
    style.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr)

/** From the edge of a page to a row, which is pressed as wide as this leaves, and from there to its words. */
internal val Edge = 12.dp

/** A full-screen page: how to go back and the state sharing is in, its name, and what is on it. */
@Composable
internal fun PageFrame(
    title: String,
    state: ConnectionState,
    span: SpanState,
    onBack: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val moves = crowded()
    Box(
        modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
            if (!moves) PageTop(state, span, onBack)
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            ) {
                if (moves) PageTop(state, span, onBack)
                PageTitle(title)
                Column(
                    modifier = Modifier.padding(start = Edge, end = Edge, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(32.dp),
                    content = content,
                )
            }
        }
    }
}

@Composable
private fun PageTop(state: ConnectionState, span: SpanState, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = Edge, end = 24.dp, top = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconAction(R.drawable.ic_back, stringResource(R.string.settings_back), onClick = onBack)
        StateWord(state, span)
    }
}

@Composable
private fun PageTitle(title: String) {
    val focus = remember { FocusRequester() }
    // Once for each time the page is opened, not again when the phone is turned.
    var said by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!said) runCatching { focus.requestFocus() }
        said = true
    }
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = LocalColors.current.ink,
        modifier = Modifier
            .padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 16.dp)
            .focusRequester(focus)
            .focusable()
            .semantics { heading() },
    )
}

/** A picture that is a button, and says what it does to whoever cannot see it. */
@Composable
internal fun IconAction(icon: Int, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.press(onClick = onClick).size(48.dp), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), contentDescription = label, tint = LocalColors.current.ink2)
    }
}

/** What belongs together on a page. Hairlines hold it, and the room around it, not a card. */
@Composable
internal fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), content = content)
}

@Composable
internal fun Line() {
    Box(Modifier.fillMaxWidth().padding(horizontal = Edge).height(1.dp).background(LocalColors.current.rule))
}

/** A sentence that stands out from the page: in the colour of a warning when it is one. */
@Composable
internal fun Notice(warns: Boolean, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalColors.current
    Column(
        modifier
            .fillMaxWidth()
            .background(if (warns) colors.warnSoft else colors.panel, RoundedCornerShape(20.dp))
            .padding(horizontal = 24.dp, vertical = 16.dp),
        content = content,
    )
}

@Composable
private fun Name(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.titleSmall, color = LocalColors.current.ink)
}

/** The technical name, then what the option is for. */
@Composable
private fun Explanation(term: String?, hint: String?) {
    val colors = LocalColors.current
    if (term != null) Text(term, style = MaterialTheme.typography.labelSmall, color = colors.muted)
    if (hint == null) return
    Spacer(Modifier.height(4.dp))
    Text(hint, style = MaterialTheme.typography.bodySmall, color = colors.ink2)
}

/** What an option is while nobody has touched it, and the way back there. */
internal class Default(val text: String, val changed: Boolean, val reset: () -> Unit)

@Composable
private fun DefaultLine(name: String, default: Default) {
    // The height of Reset, there or not, so that using an option does not move the next one.
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = Edge),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.setting_default, default.text),
            style = MaterialTheme.typography.labelSmall,
            color = LocalColors.current.muted,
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
    val colors = LocalColors.current
    val touch = remember { MutableInteractionSource() }
    val switch = @Composable {
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.accentInk,
                checkedTrackColor = colors.accent,
                uncheckedThumbColor = colors.ink2,
                uncheckedTrackColor = colors.well,
                uncheckedBorderColor = colors.edge,
            ),
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .ring(touch, away = 0.dp)
            .clip(RoundedCornerShape(Corner))
            .toggleable(checked, touch, LocalIndication.current, role = Role.Switch, onValueChange = onChange)
            .padding(start = Edge, end = Edge, top = 16.dp),
    ) {
        if (crowded()) {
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
internal fun Status(text: String, color: Color = LocalColors.current.ink) {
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
    Column(Modifier.fillMaxWidth().padding(start = Edge, end = Edge, top = 16.dp)) {
        Name(name)
        Explanation(term, hint)
        if (status != null) Status(status)
        ChoiceBar { choices.forEach { (value, label) -> Choice(label, selected = value == chosen) { onChoose(value) } } }
    }
    DefaultLine(name, default)
}

/** The choices beside each other when all their names fit whole, and under each other when not. */
@Composable
private fun ChoiceBar(choices: @Composable () -> Unit) {
    val colors = LocalColors.current
    val shape = RoundedCornerShape(Corner)
    Layout(
        choices,
        Modifier
            .padding(top = 8.dp)
            .fillMaxWidth()
            .background(colors.well, shape)
            .border(1.dp, colors.edge, shape)
            .padding(4.dp)
            .selectableGroup(),
    ) { items, room ->
        val between = 4.dp.roundToPx()
        val wanted = items.map { it.maxIntrinsicWidth(Constraints.Infinity) }
        val left = room.maxWidth - wanted.sum() - between * (items.size - 1)
        val beside = left >= 0
        val drawn = items.mapIndexed { i, item ->
            item.measure(Constraints.fixedWidth(if (beside) wanted[i] + left / items.size else room.maxWidth))
        }
        val height = if (beside) drawn.maxOf { it.height } else drawn.sumOf { it.height } + between * (drawn.size - 1)
        layout(room.maxWidth, height) {
            var at = 0
            drawn.forEach {
                if (beside) it.placeRelative(at, 0) else it.placeRelative(0, at)
                at += between + if (beside) it.width else it.height
            }
        }
    }
}

/** The chosen one has a line and heavier letters, so it is told without colour. Green would say "do this". */
@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalColors.current
    val shape = RoundedCornerShape(9.dp)
    val touch = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .ring(touch, away = 2.dp, corner = 9.dp)
            .clip(shape)
            .background(if (selected) colors.track else Color.Transparent)
            .border(1.5.dp, if (selected) colors.ink2 else Color.Transparent, shape)
            .selectable(selected, touch, LocalIndication.current, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = if (selected) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodySmall,
            color = if (selected) colors.ink else colors.ink2,
            textAlign = TextAlign.Center,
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
    Column(Modifier.fillMaxWidth().padding(start = Edge, end = Edge, top = 16.dp)) {
        Name(name)
        Explanation(term, hint)
        Row(
            modifier = Modifier.padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Field(name, value, onChange, Modifier.weight(1f), error, placeholder, keyboard)
            if (unit != null) {
                Text(unit, style = MaterialTheme.typography.bodySmall, color = LocalColors.current.ink2)
            }
        }
        if (error != null) Status(error, LocalColors.current.bad)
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
    val colors = LocalColors.current
    val touched = remember { MutableInteractionSource() }
    val focused by touched.collectIsFocusedAsState()
    val shape = RoundedCornerShape(Corner)
    val style = technical(MaterialTheme.typography.bodyMedium)
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = style.copy(color = colors.ink),
        cursorBrush = SolidColor(colors.accent),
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
                    .background(colors.well)
                    .border(
                        if (focused) 2.dp else 1.dp,
                        when {
                            error != null -> colors.bad
                            focused -> colors.accent
                            else -> colors.edge
                        },
                        shape,
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                // As wide as the field, or an address stands somewhere in the middle of a Persian one.
                if (value.isEmpty()) Text(placeholder, Modifier.fillMaxWidth(), style = style, color = colors.muted)
                Box(Modifier.fillMaxWidth(), propagateMinConstraints = true) { field() }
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
    /** Only for the groups of Settings: on every row they would say nothing. */
    icon: Int? = null,
    onClick: (() -> Unit)?,
) {
    val colors = LocalColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.press(enabled, onClick = onClick) else Modifier)
            .heightIn(min = 56.dp)
            .padding(horizontal = Edge, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (icon != null && !crowded()) {
            Icon(painterResource(icon), contentDescription = null, tint = colors.ink2, modifier = Modifier.size(24.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall, color = if (enabled) colors.ink else colors.muted)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = colors.muted)
            if (value != null) Status(value)
            if (!enabled && note != null) Status(note)
        }
        if (onClick != null && enabled) {
            Icon(painterResource(R.drawable.ic_chevron), contentDescription = null, tint = colors.muted, modifier = Modifier.size(20.dp))
        }
    }
}

/** A fact with its name. The fact moves under the name when there is no room beside it. */
@Composable
internal fun FactRow(name: String, value: String) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Edge, vertical = 12.dp).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Name(name, Modifier.padding(end = 12.dp))
        Text(value, style = technical(MaterialTheme.typography.bodyMedium), color = LocalColors.current.ink2)
    }
}

/** At the foot of a page of options, and it asks first. */
@Composable
internal fun ResetPage(onReset: () -> Unit) {
    val colors = LocalColors.current
    var asking by rememberSaveable { mutableStateOf(false) }
    QuietAction(stringResource(R.string.setting_reset_page)) { asking = true }
    if (!asking) return
    AlertDialog(
        onDismissRequest = { asking = false },
        modifier = Modifier.offTheEdges(),
        shape = RoundedCornerShape(20.dp),
        containerColor = colors.panel,
        titleContentColor = colors.ink,
        textContentColor = colors.ink2,
        title = { Text(stringResource(R.string.setting_reset_page)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(stringResource(R.string.setting_reset_page_ask)) } },
        confirmButton = {
            TextButton(onClick = { asking = false; onReset() }) {
                Text(stringResource(R.string.setting_reset), color = colors.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = { asking = false }) {
                Text(stringResource(R.string.phone_start_cancel), color = colors.ink2)
            }
        },
    )
}
