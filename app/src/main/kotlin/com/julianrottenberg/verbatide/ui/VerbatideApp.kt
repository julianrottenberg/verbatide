package com.julianrottenberg.verbatide.ui

import android.net.Uri
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.julianrottenberg.verbatide.R
import com.julianrottenberg.verbatide.ui.components.LocalInDetailPane
import com.julianrottenberg.verbatide.ui.components.LocalSettingsPane
import com.julianrottenberg.verbatide.ui.components.SettingsPane
import com.julianrottenberg.verbatide.ui.screens.AboutScreen
import com.julianrottenberg.verbatide.ui.screens.CleanupScreen
import com.julianrottenberg.verbatide.ui.screens.DiagnosticsScreen
import com.julianrottenberg.verbatide.ui.screens.DictionaryScreen
import com.julianrottenberg.verbatide.ui.screens.HistoryScreen
import com.julianrottenberg.verbatide.ui.screens.HomeScreen
import com.julianrottenberg.verbatide.ui.screens.PersonalizeScreen
import com.julianrottenberg.verbatide.ui.screens.PrivacyScreen
import com.julianrottenberg.verbatide.ui.screens.SettingsScreen
import com.julianrottenberg.verbatide.ui.screens.TonesScreen
import com.julianrottenberg.verbatide.ui.screens.TranscriptionScreen

object Routes {
    const val HOME = "home"
    const val HISTORY = "history"
    const val SETTINGS = "settings"
    const val TRANSCRIPTION = "settings/transcription"
    const val TRANSCRIPTION_PATTERN = "settings/transcription?download={download}"

    /** Transcription, offering to download [archive] right away (with the usual confirmation). */
    fun transcriptionDownload(archive: String) = "settings/transcription?download=" + Uri.encode(archive)
    const val CLEANUP = "settings/cleanup"
    const val PERSONALIZE = "settings/personalize"
    const val DICTIONARY = "settings/dictionary"
    const val TONES = "settings/tones"
    const val PRIVACY = "settings/privacy"
    const val DIAGNOSTICS = "settings/diagnostics"
    const val ABOUT = "settings/about"
}

/** What screens are allowed to do with navigation; keeps NavController out of them. */
class AppNav(
    private val controller: NavHostController,
) {
    fun back() {
        controller.popBackStack()
    }

    fun open(route: String) {
        controller.navigate(route) { launchSingleTop = true }
    }

    /** Switch top-level tab, keeping each tab's own back stack and scroll state. */
    fun openTab(route: String) {
        controller.navigate(route) {
            popUpTo(controller.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
}

private data class Tab(
    val route: String,
    val labelRes: Int,
    val icon: ImageVector,
)

private val tabs =
    listOf(
        Tab(Routes.HOME, R.string.tab_dictate, AppIcons.Mic),
        Tab(Routes.HISTORY, R.string.tab_history, AppIcons.History),
        Tab(Routes.SETTINGS, R.string.tab_settings, AppIcons.Settings),
    )

@Composable
fun VerbatideApp(startRoute: String = Routes.HOME) {
    val controller = rememberNavController()
    val nav = remember(controller) { AppNav(controller) }
    val backStack by controller.currentBackStackEntryAsState()
    val current = backStack?.destination?.route
    val showTabs = tabs.any { it.route == current }

    // Android 13+ hides the Recents thumbnail for the whole app (MainActivity).
    // Before that the only way to keep a transcript out of Recents is
    // FLAG_SECURE, which also blocks screenshots, so it is set only on the two
    // screens that show what the user dictated.
    val activity = LocalActivity.current
    val secure = Build.VERSION.SDK_INT < 33 && (current == Routes.HOME || current == Routes.HISTORY)
    DisposableEffect(activity, secure) {
        val window = activity?.window
        if (secure) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose {}
    }

    // The outer scaffold only owns the tab bar. Its content insets are zero so
    // each screen's own Scaffold still pads for the status bar; when the tab
    // bar is shown, consuming its height stops screens padding for the
    // navigation bar a second time. From 600 dp (tablets, unfolded phones,
    // landscape) the tabs move to a rail on the side, so the content column
    // is not a narrow strip above a bar stretched across the whole screen.
    BoxWithConstraints {
    val wide = maxWidth >= 600.dp
    // From 840 dp (tablets, unfolded large phones) Settings shows its list and
    // the chosen section side by side instead of one column in a wide window.
    val twoPane = maxWidth >= 840.dp
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (showTabs && !wide) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    tabs.forEach { tab ->
                        NavigationBarItem(
                            selected = current == tab.route,
                            onClick = { nav.openTab(tab.route) },
                            icon = { Icon(tab.icon, contentDescription = null) },
                            label = { Text(stringResource(tab.labelRes)) },
                        )
                    }
                }
            }
        },
    ) { inner ->
        Row(Modifier.padding(bottom = inner.calculateBottomPadding()).consumeWindowInsets(inner)) {
        if (showTabs && wide) {
            NavigationRail(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                Spacer(Modifier.height(12.dp))
                tabs.forEach { tab ->
                    NavigationRailItem(
                        selected = current == tab.route,
                        onClick = { nav.openTab(tab.route) },
                        icon = { Icon(tab.icon, contentDescription = null) },
                        label = { Text(stringResource(tab.labelRes)) },
                    )
                }
            }
        }
        NavHost(
            navController = controller,
            startDestination = startRoute,
            modifier = Modifier.weight(1f),
        ) {
            composable(Routes.HOME) { HomeScreen(nav) }
            composable(Routes.HISTORY) { HistoryScreen(nav) }
            composable(Routes.SETTINGS) { if (twoPane) SettingsTwoPane(nav) else SettingsScreen(nav) }
            composable(
                Routes.TRANSCRIPTION_PATTERN,
                arguments = listOf(navArgument("download") { type = NavType.StringType; nullable = true; defaultValue = null }),
            ) { entry -> TranscriptionScreen(nav, downloadOnOpen = entry.arguments?.getString("download")) }
            composable(Routes.CLEANUP) { CleanupScreen(nav) }
            composable(Routes.PERSONALIZE) { PersonalizeScreen(nav) }
            composable(Routes.DICTIONARY) { DictionaryScreen(nav) }
            composable(Routes.TONES) { TonesScreen(nav) }
            composable(Routes.PRIVACY) { PrivacyScreen(nav) }
            composable(Routes.DIAGNOSTICS) { DiagnosticsScreen(nav) }
            composable(Routes.ABOUT) { AboutScreen(nav) }
        }
        }
    }
    }
}

/**
 * Settings on a wide window: the list on the left, the chosen section on the
 * right (Transcription first). Sections that lead further (the dictionary,
 * app tones, a model download) still open as their own screen, and Back
 * returns here with the same section chosen.
 */
@Composable
private fun SettingsTwoPane(nav: AppNav) {
    var selected by rememberSaveable { mutableStateOf(Routes.TRANSCRIPTION) }
    Row(Modifier.fillMaxSize()) {
        CompositionLocalProvider(
            LocalSettingsPane provides SettingsPane(selected) { selected = it },
        ) {
            Box(Modifier.width(360.dp).fillMaxHeight()) { SettingsScreen(nav) }
        }
        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        CompositionLocalProvider(LocalInDetailPane provides true) {
            Box(Modifier.weight(1f).fillMaxHeight()) {
                // Keyed, so each section gets its own state and scroll position.
                key(selected) {
                    when (selected) {
                        Routes.CLEANUP -> CleanupScreen(nav)
                        Routes.PERSONALIZE -> PersonalizeScreen(nav)
                        Routes.PRIVACY -> PrivacyScreen(nav)
                        Routes.DIAGNOSTICS -> DiagnosticsScreen(nav)
                        Routes.ABOUT -> AboutScreen(nav)
                        else -> TranscriptionScreen(nav)
                    }
                }
            }
        }
    }
}
