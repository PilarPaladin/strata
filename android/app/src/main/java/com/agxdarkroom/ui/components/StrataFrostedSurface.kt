package com.agxdarkroom.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.agxdarkroom.ui.theme.StrataTheme

/**
 * Reusable One UI 9 frosted dark glass container for floating viewfinder sub-bars,
 * aspect ratio popovers, and stock/compare pills.
 */
@Composable
fun StrataFrostedSurface(
    modifier: Modifier = Modifier,
    shape: Shape = StrataTheme.shapes.subBar,
    backgroundColor: Color = StrataTheme.colors.scrimFrosted,
    borderColor: Color = StrataTheme.colors.hairlineBorder,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(backgroundColor)
            .border(width = 0.75.dp, color = borderColor, shape = shape),
        contentAlignment = contentAlignment,
        content = content
    )
}
