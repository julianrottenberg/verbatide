package com.julianrottenberg.verbatide.ui.screens

import androidx.compose.runtime.Composable
import com.julianrottenberg.verbatide.ui.AppNav
import com.julianrottenberg.verbatide.ui.components.ScreenScaffold

@Composable
fun DictionaryScreen(nav: AppNav) {
    ScreenScaffold(title = "Dictionary", onBack = nav::back) {
    }
}
