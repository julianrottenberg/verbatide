package com.julianrottenberg.verbatide.ui.components

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MediumTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.ui.AppIcons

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
