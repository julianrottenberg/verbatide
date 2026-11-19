package com.julianrottenberg.verbatide.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.julianrottenberg.verbatide.R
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
    fun transcriptionDownload(archive: String) = "settings/transcription?download=" + android.net.Uri.encode(archive)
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
    val activity = androidx.activity.compose.LocalActivity.current
    val secure = android.os.Build.VERSION.SDK_INT < 33 && (current == Routes.HOME || current == Routes.HISTORY)
    androidx.compose.runtime.DisposableEffect(activity, secure) {
        val window = activity?.window
        if (secure) {
            window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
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
            composable(Routes.SETTINGS) { SettingsScreen(nav) }
            composable(
                Routes.TRANSCRIPTION_PATTERN,
                arguments = listOf(androidx.navigation.navArgument("download") { type = androidx.navigation.NavType.StringType; nullable = true; defaultValue = null }),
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
