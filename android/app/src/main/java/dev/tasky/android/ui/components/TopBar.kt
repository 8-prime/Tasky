package dev.tasky.android.ui.components

import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.tasky.android.ui.theme.BrandTopBarEffect
import dev.tasky.android.ui.theme.TaskyColors

/** A [TopAppBar] in the brand colors (teal in light mode), with matching status bar icons. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskyTopAppBar(
    title: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    BrandTopBarEffect()
    TopAppBar(title = title, modifier = modifier, navigationIcon = navigationIcon, actions = actions, colors = TaskyColors.topAppBar())
}
