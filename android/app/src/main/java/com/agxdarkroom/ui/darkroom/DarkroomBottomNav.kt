package com.agxdarkroom.ui.darkroom

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.agxdarkroom.R
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.components.strataSafeBottomPadding
import com.agxdarkroom.ui.theme.StrataTheme

/**
 * Pure-black One UI 9 5-tab icon-only Darkroom bottom navigation bar with generous
 * `strataSafeBottomPadding()` clearance above Samsung's gesture navigation pill:
 * 1. Crop & Straighten
 * 2. Stocks & Optics (3 overlapping circles)
 * 3. Color & Light (One UI sun — default active)
 * 4. Physics & Chemistry (Atom)
 * 5. 3D Grain Microscope (Microscope — opens Microscope screen)
 */
@Composable
fun DarkroomBottomNav(
    activeTab: DarkroomToolTab,
    hasLoadedNegative: Boolean,
    onSelectTab: (DarkroomToolTab) -> Unit,
    onOpenMicroscope: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.canvas)
            .strataSafeBottomPadding(StrataTheme.spacing.darkroomBottomNavBuffer)
            .padding(top = 6.dp, start = 8.dp, end = 8.dp)
            .height(48.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        DarkroomNavIconButton(
            iconRes = R.drawable.ic_strata_crop,
            contentDescription = "Crop & Straighten",
            selected = activeTab == DarkroomToolTab.CROP,
            onClick = { onSelectTab(DarkroomToolTab.CROP) }
        )
        DarkroomNavIconButton(
            iconRes = R.drawable.ic_strata_film_circles,
            contentDescription = "Stocks & Optics",
            selected = activeTab == DarkroomToolTab.STOCKS_OPTICS,
            onClick = { onSelectTab(DarkroomToolTab.STOCKS_OPTICS) }
        )
        DarkroomNavIconButton(
            iconRes = R.drawable.ic_strata_sun,
            contentDescription = "Color & Light",
            selected = activeTab == DarkroomToolTab.COLOR_LIGHT,
            onClick = { onSelectTab(DarkroomToolTab.COLOR_LIGHT) }
        )
        DarkroomNavIconButton(
            iconRes = R.drawable.ic_agx_physics,
            contentDescription = "Physics & Chemistry",
            selected = activeTab == DarkroomToolTab.PHYSICS,
            onClick = { onSelectTab(DarkroomToolTab.PHYSICS) }
        )
        DarkroomNavIconButton(
            iconRes = R.drawable.ic_agx_microscope,
            contentDescription = "3D Grain Microscope",
            selected = activeTab == DarkroomToolTab.MICROSCOPE,
            enabled = hasLoadedNegative,
            onClick = onOpenMicroscope
        )
    }
}

@Composable
private fun DarkroomNavIconButton(
    @DrawableRes iconRes: Int,
    contentDescription: String,
    selected: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true
) {
    val colors = StrataTheme.colors
    val tint = when {
        !enabled -> colors.textMuted.copy(alpha = 0.45f)
        selected -> colors.accentPrimary
        else -> colors.textSecondary
    }

    Box(
        modifier = Modifier
            .size(46.dp)
            .clip(CircleShape)
            .strataPressable(enabled = enabled, pressedScale = 0.88f, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
    }
}
