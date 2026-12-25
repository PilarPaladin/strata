package com.agxdarkroom.ui.filmroll

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.agxdarkroom.data.NegativeEntity
import com.agxdarkroom.ui.theme.StrataTheme

/**
 * Centered Full-Bleed One UI 9 Filmstrip Scrubber:
 * Uses exact half-viewport horizontal content padding so the active thumbnail ALWAYS sits
 * dead-center horizontally — even on the very first (index 0) and very last photo.
 */
@Composable
fun CenteredFilmstripScrubber(
    negatives: List<NegativeEntity>,
    activeIndex: Int,
    thumbMode: LightboxViewMode,
    onSelectIndex: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    if (negatives.isEmpty()) return
    val colors = StrataTheme.colors
    val motion = StrataTheme.motion
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = activeIndex.coerceIn(0, negatives.lastIndex)
    )

    LaunchedEffect(activeIndex, negatives.size) {
        val safeIdx = activeIndex.coerceIn(0, (negatives.size - 1).coerceAtLeast(0))
        listState.animateScrollToItem(index = safeIdx, scrollOffset = 0)
    }

    val activeWidth = 46.dp
    val inactiveWidth = 34.dp
    val activeHeight = 52.dp
    val inactiveHeight = 42.dp

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(58.dp),
        contentAlignment = Alignment.Center
    ) {
        val sidePad = ((maxWidth - activeWidth) * 0.5f).coerceAtLeast(0.dp)

        LazyRow(
            state = listState,
            contentPadding = PaddingValues(horizontal = sidePad),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxSize()
        ) {
            itemsIndexed(
                items = negatives,
                key = { _, item -> item.id }
            ) { index, entity ->
                val isSelected = index == activeIndex
                val width by animateDpAsState(
                    targetValue = if (isSelected) activeWidth else inactiveWidth,
                    animationSpec = motion.springSnappy(),
                    label = "scrubberThumbW"
                )
                val height by animateDpAsState(
                    targetValue = if (isSelected) activeHeight else inactiveHeight,
                    animationSpec = motion.springSnappy(),
                    label = "scrubberThumbH"
                )
                val borderColor by animateColorAsState(
                    targetValue = if (isSelected) colors.surfaceChipFilled else colors.hairlineBorder,
                    animationSpec = motion.fastTween(),
                    label = "scrubberThumbBorder"
                )
                val shape = RoundedCornerShape(if (isSelected) 7.dp else 5.dp)
                val bmp = rememberCachedThumb(entity, thumbMode, maxEdgePx = 140)

                Box(
                    modifier = Modifier
                        .size(
                            width = width.coerceAtLeast(24.dp),
                            height = height.coerceAtLeast(28.dp)
                        )
                        .clip(shape)
                        .background(colors.surfaceSheet)
                        .border(
                            width = if (isSelected) 2.dp else 0.5.dp,
                            color = borderColor,
                            shape = shape
                        )
                        .clickable { onSelectIndex(index) },
                    contentAlignment = Alignment.Center
                ) {
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
    }
}
