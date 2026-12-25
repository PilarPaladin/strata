package com.agxdarkroom.ui.filmroll

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.collectIsDraggedAsState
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.agxdarkroom.data.NegativeEntity
import com.agxdarkroom.ui.theme.StrataTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlin.math.abs

/**
 * Live-Scrubbing Centered Full-Bleed One UI 9 Filmstrip Scrubber:
 * - Uses half-viewport horizontal padding so the active thumbnail ALWAYS sits dead-center
 *   (including on index 0 and the last photo).
 * - Continuously scrubs the main photo in real time as the user drags or flings the filmstrip,
 *   emitting subtle haptic ticks on each item crossing center and snapping smoothly on release.
 */
@Composable
fun CenteredFilmstripScrubber(
    negatives: List<NegativeEntity>,
    activeIndex: Int,
    thumbMode: LightboxViewMode,
    onScrubToIndex: (Int) -> Unit,
    onTapIndex: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    if (negatives.isEmpty()) return
    val colors = StrataTheme.colors
    val motion = StrataTheme.motion
    val haptic = LocalHapticFeedback.current
    val safeActive = activeIndex.coerceIn(0, negatives.lastIndex)

    val listState = rememberLazyListState(initialFirstVisibleItemIndex = safeActive)
    val snapFlingBehavior = rememberSnapFlingBehavior(
        lazyListState = listState,
        snapPosition = SnapPosition.Center
    )
    val isDragged by listState.interactionSource.collectIsDraggedAsState()
    var userScrubbing by remember { mutableStateOf(false) }
    var lastCenteredIndex by remember { mutableIntStateOf(safeActive) }

    val latestActive by rememberUpdatedState(safeActive)
    val latestOnScrub by rememberUpdatedState(onScrubToIndex)

    // Enter user-scrubbing mode on drag; exit once scroll/fling settles and snap cleanly
    LaunchedEffect(isDragged, listState.isScrollInProgress) {
        if (isDragged) {
            userScrubbing = true
        } else if (userScrubbing && !listState.isScrollInProgress) {
            userScrubbing = false
            val target = lastCenteredIndex.coerceIn(0, negatives.lastIndex)
            listState.animateScrollToItem(index = target, scrollOffset = 0)
        }
    }

    // Continuous center-slot detection while user is scrubbing/flinging the filmstrip
    LaunchedEffect(listState, negatives.size) {
        snapshotFlow {
            if (!userScrubbing) return@snapshotFlow null
            val info = listState.layoutInfo
            val visible = info.visibleItemsInfo
            if (visible.isEmpty()) return@snapshotFlow null
            val viewportCenter = (info.viewportStartOffset + info.viewportEndOffset) / 2
            visible.minByOrNull { item ->
                val itemCenter = item.offset + item.size / 2
                abs(itemCenter - viewportCenter)
            }?.index
        }
            .filterNotNull()
            .distinctUntilChanged()
            .collect { centeredIdx ->
                val clamped = centeredIdx.coerceIn(0, (negatives.size - 1).coerceAtLeast(0))
                lastCenteredIndex = clamped
                if (clamped != latestActive) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    latestOnScrub(clamped)
                }
            }
    }

    // Sync filmstrip to dead-center when the user swipes the main pager instead of the strip
    LaunchedEffect(safeActive, negatives.size) {
        if (!userScrubbing) {
            lastCenteredIndex = safeActive
            listState.animateScrollToItem(index = safeActive, scrollOffset = 0)
        }
    }

    val activeWidth = 48.dp
    val inactiveWidth = 34.dp
    val activeHeight = 54.dp
    val inactiveHeight = 42.dp

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(60.dp),
        contentAlignment = Alignment.Center
    ) {
        val sidePad = ((maxWidth - activeWidth) * 0.5f).coerceAtLeast(0.dp)

        LazyRow(
            state = listState,
            flingBehavior = snapFlingBehavior,
            contentPadding = PaddingValues(horizontal = sidePad),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxSize()
        ) {
            itemsIndexed(
                items = negatives,
                key = { _, item -> item.id }
            ) { index, entity ->
                val isSelected = index == safeActive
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
                val shape = RoundedCornerShape(if (isSelected) 8.dp else 5.dp)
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
                        .clickable {
                            userScrubbing = false
                            lastCenteredIndex = index
                            onTapIndex(index)
                        },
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
