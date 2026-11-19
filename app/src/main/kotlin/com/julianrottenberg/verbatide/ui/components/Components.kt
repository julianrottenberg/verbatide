package com.julianrottenberg.verbatide.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MediumTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.ui.AppIcons
import com.julianrottenberg.verbatide.ui.theme.SectionLabelStyle

/** Reading width cap so rows stay legible on tablets and foldables. */
val MaxContentWidth = 640.dp

/** Width of a screen that lays its content out in two columns (see [ScreenScaffold]'s `secondary`). */
val MaxTwoColumnWidth = 1040.dp

/** Space a screen needs before it splits into two columns. */
private val TwoColumnMinWidth = 720.dp

/**
 * The two-pane Settings layout on wide windows: the list's rows select the
 * section shown beside it instead of navigating to it. Null in one pane.
 */
class SettingsPane(
    val selected: String,
    val select: (String) -> Unit,
)

val LocalSettingsPane = compositionLocalOf<SettingsPane?> { null }

/** True for a screen shown as the detail pane next to the Settings list. */
val LocalInDetailPane = staticCompositionLocalOf { false }

/**
 * Standard screen: collapsing medium title, back arrow when [onBack] is set,
 * and a LazyColumn that receives the scaffold's inner padding exactly once
 * (so the last row always clears the navigation bar).
 *
 * [secondary] is the rest of a long screen. In one column it simply follows
 * [content]; from [TwoColumnMinWidth] of free width it becomes a second
 * column beside it, so a wide window is filled instead of a lone 640 dp strip.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScreenScaffold(
    title: String,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    snackbarHostState: SnackbarHostState? = null,
    listState: LazyListState = rememberLazyListState(),
    floatingActionButton: @Composable () -> Unit = {},
    header: (@Composable ColumnScope.() -> Unit)? = null,
    secondary: (LazyListScope.() -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    // Measured from the space this screen actually gets (a navigation rail
    // may take part of the window), not from the whole screen width.
    BoxWithConstraints {
    val twoColumns = secondary != null && maxWidth >= TwoColumnMinWidth
    val contentWidth = if (twoColumns) MaxTwoColumnWidth else MaxContentWidth
    val sideInset = ((maxWidth - contentWidth) / 2).coerceAtLeast(0.dp)
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            MediumTopAppBar(
                title = {
                    Text(
                        title,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                },
                navigationIcon = {
                    // In the detail pane the list is right beside it: no back.
                    if (onBack != null && !LocalInDetailPane.current) {
                        IconButton(onClick = onBack) {
                            Icon(AppIcons.ArrowBack, contentDescription = stringResource(R.string.action_back))
                        }
                    }
                },
                actions = actions,
                scrollBehavior = scrollBehavior,
                // On wide screens the content is centred at MaxContentWidth;
                // inset the bar the same amount so the back arrow and title
                // line up with it, while the bar background stays full width.
                windowInsets = TopAppBarDefaults.windowInsets.add(WindowInsets(left = sideInset, right = sideInset)),
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
            )
        },
        snackbarHost = { snackbarHostState?.let { SnackbarHost(it) } },
        floatingActionButton = floatingActionButton,
        containerColor = MaterialTheme.colorScheme.background,
    ) { inner ->
        val listPadding =
            PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = inner.calculateBottomPadding() + 24.dp)
        Box(Modifier.fillMaxSize().padding(top = inner.calculateTopPadding()), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = contentWidth).fillMaxSize()) {
                header?.invoke(this)
                if (twoColumns) {
                    Row(Modifier.fillMaxSize()) {
                        LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxHeight(), contentPadding = listPadding, content = content)
                        LazyColumn(modifier = Modifier.weight(1f).fillMaxHeight(), contentPadding = listPadding, content = secondary!!)
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = listPadding,
                        verticalArrangement = Arrangement.spacedBy(0.dp),
                    ) {
                        content()
                        secondary?.invoke(this)
                    }
                }
            }
        }
    }
    }
}

/** Uppercase-ish label that starts a group; announced as a heading by TalkBack. */
@Composable
fun SectionHeader(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = SectionLabelStyle,
        color = MaterialTheme.colorScheme.primary,
        modifier =
            modifier
                .padding(start = 8.dp, end = 8.dp, top = 24.dp, bottom = 8.dp)
                .semantics { heading() },
    )
}

/**
 * A titled panel of related rows. Rows inside are separated by inset dividers;
 * the panel itself is a quiet rounded surface, not a card per row.
 */
fun LazyListScope.settingsGroup(
    title: String?,
    key: String? = title,
    footer: String? = null,
    rows: List<@Composable () -> Unit>,
) {
    if (rows.isEmpty()) return
    item(key = key?.let { "group-$it" }) {
        Column {
            if (title != null) SectionHeader(title)
            SettingsPanel {
                rows.forEachIndexed { i, row ->
                    if (i > 0) HorizontalDivider(Modifier.padding(start = 56.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                    row()
                }
            }
            if (footer != null) {
                Text(
                    footer,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                )
            }
        }
    }
}

@Composable
fun SettingsPanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp,
    ) {
        Column(Modifier.padding(vertical = 4.dp), content = content)
    }
}

/**
 * Height of one title line at the current font scale. Icons and switches sit
 * in a box this tall at the top of the row, so on a row whose text wraps they
 * stay beside the title instead of drifting to the middle of the whole row.
 */
@Composable
fun rowLineHeight(): Dp = with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.lineHeight.toDp() }

@Composable
private fun RowIcon(
    icon: ImageVector?,
    enabled: Boolean = true,
) {
    Box(Modifier.width(40.dp).height(rowLineHeight()), contentAlignment = Alignment.CenterStart) {
        if (icon != null) {
            val tint = MaterialTheme.colorScheme.onSurfaceVariant
            Icon(icon, contentDescription = null, tint = if (enabled) tint else tint.copy(alpha = 0.38f), modifier = Modifier.size(24.dp))
        }
    }
}

@Composable
private fun RowTexts(
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    enabled: Boolean = true,
) {
    Column(modifier, verticalArrangement = Arrangement.Center) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) titleColor else titleColor.copy(alpha = 0.38f))
        if (!subtitle.isNullOrBlank()) {
            val sub = MaterialTheme.colorScheme.onSurfaceVariant
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) sub else sub.copy(alpha = 0.6f),
            )
        }
    }
}

/** Navigational or action row. A chevron is shown when it opens another screen. */
@Composable
fun SettingsRow(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    destructive: Boolean = false,
    showChevron: Boolean = false,
    onLongClickLabel: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    /** The section shown beside the list in the two-pane Settings layout. */
    selected: Boolean = false,
    onClick: (() -> Unit)?,
) {
    val color =
        when {
            // A disabled destructive row is grey like any disabled row: a
            // faded red reads as pale pink and fails contrast for no benefit.
            destructive && enabled -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurface
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .then(if (selected) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
                .then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier)
                .then(if (selected) Modifier.semantics { this.selected = true } else Modifier)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = if (subtitle.isNullOrBlank()) Alignment.CenterVertically else Alignment.Top,
    ) {
        RowIcon(icon, enabled)
        RowTexts(
            title,
            subtitle,
            titleColor = color,
            modifier = Modifier.weight(1f),
            enabled = enabled,
        )
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
        if (showChevron) {
            Icon(
                AppIcons.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp).align(Alignment.CenterVertically),
            )
        }
    }
}

/**
 * Whole row toggles; the Switch is visual only (onCheckedChange = null), so
 * TalkBack announces one "switch, on/off" control instead of two.
 *
 * [detail] is longer explanatory text. It runs under the title and the switch
 * at the full row width, so a long sentence does not squeeze into the narrow
 * column between the icon and the switch.
 */
@Composable
fun SwitchRow(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    checked: Boolean,
    enabled: Boolean = true,
    detail: String? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    val lineHeight = rowLineHeight()
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
                .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = if (subtitle.isNullOrBlank()) Alignment.CenterVertically else Alignment.Top) {
            RowIcon(icon, enabled)
            RowTexts(title, subtitle, modifier = Modifier.weight(1f), enabled = enabled)
            Spacer(Modifier.width(12.dp))
            // Centred on the first line, whatever the font scale.
            Box(Modifier.height(lineHeight), contentAlignment = Alignment.Center) {
                Switch(checked = checked, onCheckedChange = null, enabled = enabled)
            }
        }
        if (!detail.isNullOrBlank()) {
            Text(
                detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.6f),
                modifier = Modifier.padding(start = 40.dp, top = 8.dp),
            )
        }
    }
}

/** One option of a single-choice list; the row is the radio button. */
@Composable
fun RadioRow(
    title: String,
    subtitle: String? = null,
    selected: Boolean,
    enabled: Boolean = true,
    onSelect: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        // With a subtitle (which wraps at large text sizes) the radio stays
        // beside the title it belongs to instead of drifting to the middle.
        verticalAlignment = if (subtitle == null) Alignment.CenterVertically else Alignment.Top,
    ) {
        Box(Modifier.width(40.dp).height(rowLineHeight()), contentAlignment = Alignment.CenterStart) {
            RadioButton(selected = selected, onClick = null, enabled = enabled)
        }
        RowTexts(title, subtitle, modifier = Modifier.weight(1f), enabled = enabled)
    }
}

/** Small status dot + label used in summaries. Never color alone: the label says it. */
@Composable
fun StatusPill(
    text: String,
    container: Color,
    content: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    Surface(color = container, contentColor = content, shape = CircleShape, modifier = modifier) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Empty list placeholder: names what will appear and offers the next step. */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(72.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(32.dp))
        }
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        action?.invoke()
    }
}

/**
 * Confirmation for anything that deletes or overwrites. The confirm button
 * names the action ("Delete 12 recordings"), never just "OK".
 */
@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirmLabel: String,
    destructive: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String? = null,
    icon: ImageVector? = if (destructive) AppIcons.Delete else null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = icon?.let { { Icon(it, contentDescription = null) } },
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm()
                    onDismiss()
                },
                colors =
                    if (destructive) {
                        ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    } else {
                        ButtonDefaults.textButtonColors()
                    },
            ) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismissLabel ?: stringResource(R.string.action_cancel)) } },
    )
}

/**
 * Single-field text dialog with inline validation. [validate] returns an
 * error message or null; Save is disabled while there is an error.
 * [secret] masks the value with a show/hide toggle (for API keys).
 */
@Composable
fun TextFieldDialog(
    title: String,
    initial: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
    label: String? = null,
    supportingText: String? = null,
    placeholder: String? = null,
    secret: Boolean = false,
    singleLine: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
    saveLabel: String? = null,
    validate: (String) -> String? = { null },
    extraButton: (@Composable () -> Unit)? = null,
) {
    // A secret is never put in saved instance state: that bundle is written
    // outside the encrypted key store. After process death the user re-types it.
    var value by if (secret) remember { mutableStateOf(initial) } else rememberSaveable { mutableStateOf(initial) }
    var reveal by remember { mutableStateOf(false) }
    val error = validate(value)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = label?.let { { Text(it) } },
                    placeholder = placeholder?.let { { Text(it) } },
                    singleLine = singleLine,
                    minLines = if (singleLine) 1 else 4,
                    isError = error != null && value.isNotEmpty(),
                    supportingText = {
                        val msg = if (error != null && value.isNotEmpty()) error else supportingText
                        if (msg != null) Text(msg)
                    },
                    visualTransformation = if (secret && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = if (secret) KeyboardType.Password else keyboardType,
                            autoCorrectEnabled = !secret,
                        ),
                    trailingIcon =
                        if (secret) {
                            {
                                IconButton(onClick = { reveal = !reveal }) {
                                    Icon(
                                        if (reveal) AppIcons.VisibilityOff else AppIcons.Visibility,
                                        contentDescription = if (reveal) stringResource(R.string.dialog_hide_key) else stringResource(R.string.dialog_show_key),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                    modifier = Modifier.fillMaxWidth(),
                )
                extraButton?.invoke()
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(value.trim())
                    onDismiss()
                },
                enabled = error == null,
            ) { Text(saveLabel ?: stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Single-choice dialog for short option lists (language, reasoning, ...). */
@Composable
fun <T> ChoiceDialog(
    title: String,
    options: List<T>,
    selected: T?,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
    description: ((T) -> String?)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn {
                items(options.size) { i ->
                    val o = options[i]
                    RadioRow(
                        title = label(o),
                        subtitle = description?.invoke(o),
                        selected = o == selected,
                        onSelect = {
                            onSelect(o)
                            onDismiss()
                        },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}
