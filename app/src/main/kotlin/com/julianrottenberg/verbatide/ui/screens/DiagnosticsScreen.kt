package com.julianrottenberg.verbatide.ui.screens

import androidx.compose.runtime.Composable
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold

@Composable
fun DiagnosticsScreen(nav: AppNav) {
    ScreenScaffold(title = "Diagnostics", onBack = nav::back) {
    }
}
