package com.agxdarkroom.ui.filmroll

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.agxdarkroom.R
import com.agxdarkroom.ui.components.StrataPillCircleButton
import com.agxdarkroom.ui.components.StrataSurfacePill
import com.agxdarkroom.ui.theme.StrataTheme

/**
 * Floating 4-Icon One UI 9 Photo Viewer Action Pill (surfaceCapsule, icon-only, no Share, no AI star):
 * 1. Heart — toggles Favorite (red fill when active; protects DNG from Auto-Purge)
 * 2. Edit (Pencil) — opens Darkroom
 * 3. Save (Download) — opens Save to Gallery ExportSheet
 * 4. Delete (Trash) — deletes with clean confirmation sheet
 */
@Composable
fun ViewerActionPill(
    isFavorite: Boolean,
    isBusy: Boolean,
    onToggleFavorite: () -> Unit,
    onEditClick: () -> Unit,
    onSaveClick: () -> Unit,
    onDeleteClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val motion = StrataTheme.motion

    val heartTint by animateColorAsState(
        targetValue = if (isFavorite) colors.favoriteHeart else colors.textPrimary,
        animationSpec = motion.fastTween(),
        label = "viewerFavoriteHeartTint"
    )

    StrataSurfacePill(
        modifier = modifier,
        height = 54.dp,
        backgroundColor = colors.surfaceCapsule
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            StrataPillCircleButton(
                iconRes = if (isFavorite) R.drawable.ic_strata_heart_filled else R.drawable.ic_strata_heart_outline,
                contentDescription = if (isFavorite) "Remove from Favorites" else "Add to Favorites",
                tint = heartTint,
                size = 44.dp,
                iconSize = 22.dp,
                onClick = onToggleFavorite
            )

            StrataPillCircleButton(
                iconRes = R.drawable.ic_agx_edit,
                contentDescription = "Edit in Darkroom",
                tint = colors.textPrimary,
                size = 44.dp,
                iconSize = 21.dp,
                enabled = !isBusy,
                onClick = onEditClick
            )

            StrataPillCircleButton(
                iconRes = R.drawable.ic_strata_download,
                contentDescription = "Save to Gallery",
                tint = colors.textPrimary,
                size = 44.dp,
                iconSize = 22.dp,
                enabled = !isBusy,
                onClick = onSaveClick
            )

            StrataPillCircleButton(
                iconRes = R.drawable.ic_agx_delete,
                contentDescription = "Delete Negative",
                tint = colors.textPrimary,
                size = 44.dp,
                iconSize = 21.dp,
                enabled = !isBusy,
                onClick = onDeleteClick
            )
        }
    }
}
