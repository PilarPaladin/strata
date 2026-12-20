package com.agxdarkroom.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Samsung One UI rounded dark tray (#17171A, 24dp corners, 116-128dp compact height).
 * Only ONE tray is displayed at a time above the bottom tool bar.
 */
@Composable
fun OneUiToolTray(
    visible: Boolean,
    modifier: Modifier = Modifier,
    minHeight: Dp = OneUiTokens.TrayMinHeight,
    content: @Composable ColumnScope.() -> Unit
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + expandVertically(expandFrom = Alignment.Bottom),
        exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp)
                .defaultMinSize(minHeight = minHeight)
                .clip(OneUiTokens.TrayShape)
                .background(OneUiTokens.TraySurface)
                .border(1.dp, OneUiTokens.Hairline, OneUiTokens.TrayShape)
                .padding(horizontal = OneUiTokens.SidePadding, vertical = 12.dp),
            content = content
        )
    }
}
