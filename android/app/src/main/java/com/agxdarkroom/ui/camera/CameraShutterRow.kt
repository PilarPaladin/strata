package com.agxdarkroom.ui.camera

import android.graphics.Bitmap
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.agxdarkroom.R
import com.agxdarkroom.ui.theme.StrataTheme

/**
 * Clean One UI 9 Shutter Row (clean pure black below — no mode rail):
 * - Left: 46dp circular Film Roll thumbnail with 1.5dp accentPrimary ring + yellow frame count below
 *   (count smoothly fades out when the Film Strip is open).
 * - Center: Pure solid white 68dp One UI circular shutter button with subtle press scale animation.
 * - Right: 46dp circular surfaceCapsule camera-switch button.
 * All three circles share the exact same vertical centerline.
 */
@Composable
fun CameraShutterRow(
    latestThumbBitmap: Bitmap?,
    frameCount: Int,
    hideFrameCount: Boolean,
    iconRotation: Float,
    isFlashPrecaptureActive: Boolean,
    isCaptureInProgress: Boolean,
    shutterScale: Float,
    canFlipCamera: Boolean,
    onOpenFilmRoll: () -> Unit,
    onShutterClick: () -> Unit,
    onFlipCamera: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    val counterAlpha by animateFloatAsState(
        targetValue = if (!hideFrameCount && frameCount > 0) 1f else 0f,
        animationSpec = motion.fastTween(),
        label = "filmRollCounterAlpha"
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(92.dp)
            .padding(horizontal = 36.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Left: 46dp Film Roll thumbnail centered vertically + yellow count tucked underneath
        Box(
            modifier = Modifier.height(92.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceCapsule)
                    .border(1.5.dp, colors.accentPrimary, CircleShape)
                    .clickable(onClick = onOpenFilmRoll),
                contentAlignment = Alignment.Center
            ) {
                if (latestThumbBitmap != null) {
                    Image(
                        bitmap = latestThumbBitmap.asImageBitmap(),
                        contentDescription = "Open Film Roll",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .rotate(iconRotation)
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_agx_film_roll),
                        contentDescription = "Open Film Roll",
                        tint = colors.textPrimary,
                        modifier = Modifier
                            .size(20.dp)
                            .rotate(iconRotation)
                    )
                }
            }

            Text(
                text = frameCount.toString(),
                style = typography.counter,
                color = colors.accentPrimary,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 2.dp)
                    .alpha(counterAlpha)
            )
        }

        // Center: Pure solid white 68dp One UI circular shutter button
        val shutterBorderColor = if (isFlashPrecaptureActive) {
            val pulseTransition = rememberInfiniteTransition(label = "flashPrecapturePulse")
            val pulse by pulseTransition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 340),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "flashPrecapturePulseVal"
            )
            lerp(colors.accentPrimary, colors.shutterFill, pulse)
        } else {
            colors.canvas.copy(alpha = 0f)
        }

        Box(
            modifier = Modifier
                .size(76.dp)
                .clip(CircleShape)
                .then(
                    if (isFlashPrecaptureActive) {
                        Modifier.border(2.5.dp, shutterBorderColor, CircleShape)
                    } else {
                        Modifier
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .scale(shutterScale)
                    .clip(CircleShape)
                    .background(
                        colors.shutterFill.copy(alpha = if (isCaptureInProgress) 0.78f else 1.0f)
                    )
                    .clickable(enabled = !isCaptureInProgress, onClick = onShutterClick)
            )
        }

        // Right: 46dp circular surfaceCapsule camera-switch button (same centerline)
        Box(
            modifier = Modifier.height(92.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceCapsule)
                    .border(0.75.dp, colors.hairlineBorder, CircleShape)
                    .clickable(enabled = canFlipCamera, onClick = onFlipCamera),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_agx_flip_camera),
                    contentDescription = "Switch Camera",
                    tint = if (canFlipCamera) colors.textPrimary else colors.textMuted,
                    modifier = Modifier
                        .size(21.dp)
                        .rotate(iconRotation)
                )
            }
        }
    }
}
