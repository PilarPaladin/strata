package com.agxdarkroom.ui.camera

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.agxdarkroom.R
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.theme.StrataTheme

/**
 * Clean One UI 9 Shutter Row (clean pure black below — no mode rail):
 * - Left: 46dp circular Film Roll thumbnail with 1.5dp accentPrimary ring + yellow frame count below
 *   (rotates cleanly in landscape, fades out when Film Strip is open).
 * - Center: Pure solid white 68dp One UI circular shutter button (shows clean stop square during
 *   active Timer countdown so tapping shutter cancels cleanly).
 * - Right: 46dp circular surfaceCapsule camera-switch button with flagship 180-degree spin animation.
 */
@Composable
fun CameraShutterRow(
    latestThumbBitmap: Bitmap?,
    frameCount: Int,
    hideFrameCount: Boolean,
    iconRotation: Float,
    isFlashPrecaptureActive: Boolean,
    isCaptureInProgress: Boolean,
    isTimerCountingDown: Boolean,
    shutterTriggered: Boolean,
    canFlipCamera: Boolean,
    onOpenFilmRoll: () -> Unit,
    onShutterClick: () -> Unit,
    onFlipCamera: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = StrataTheme.colors
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    val counterVisible = !hideFrameCount && frameCount > 0
    val counterAlpha by animateFloatAsState(
        targetValue = if (counterVisible) 1f else 0f,
        animationSpec = motion.fastTween(),
        label = "filmRollCounterAlpha"
    )
    val counterScale by animateFloatAsState(
        targetValue = if (counterVisible) 1f else 0.80f,
        animationSpec = motion.fastTween(),
        label = "filmRollCounterScale"
    )

    val shutterInteraction = remember { MutableInteractionSource() }
    val shutterTouchDown by shutterInteraction.collectIsPressedAsState()
    val shutterScale by animateFloatAsState(
        targetValue = if (shutterTouchDown || shutterTriggered) 0.88f else 1.0f,
        animationSpec = motion.springTactile(),
        label = "shutterTactileScale"
    )

    var flipSpinTarget by remember { mutableFloatStateOf(0f) }
    val flipSpin by animateFloatAsState(
        targetValue = flipSpinTarget,
        animationSpec = motion.morphTween(),
        label = "cameraFlipSpin"
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(92.dp)
            .padding(horizontal = 36.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Left: 46dp Film Roll thumbnail centered vertically + landscape-rotating yellow count below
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
                    .strataPressable(pressedScale = 0.90f, onClick = onOpenFilmRoll),
                contentAlignment = Alignment.Center
            ) {
                AnimatedContent(
                    targetState = latestThumbBitmap,
                    transitionSpec = {
                        (fadeIn(motion.mediumTween()) + scaleIn(initialScale = 1.12f, animationSpec = motion.mediumTween())) togetherWith
                            fadeOut(motion.exitTween())
                    },
                    label = "filmRollThumbCrossfade"
                ) { bmp ->
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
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
            }

            Text(
                text = frameCount.toString(),
                style = typography.counter,
                color = colors.accentPrimary,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 2.dp)
                    .graphicsLayer {
                        alpha = counterAlpha
                        scaleX = counterScale
                        scaleY = counterScale
                        rotationZ = iconRotation
                    }
            )
        }

        // Center: Pure solid white 68dp One UI circular shutter button
        val showActiveRing = isFlashPrecaptureActive || isTimerCountingDown
        val shutterBorderColor = if (showActiveRing) {
            val pulseTransition = rememberInfiniteTransition(label = "shutterPulse")
            val pulse by pulseTransition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 360),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "shutterPulseVal"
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
                    if (showActiveRing) {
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
                    .graphicsLayer {
                        scaleX = shutterScale
                        scaleY = shutterScale
                    }
                    .clip(CircleShape)
                    .background(
                        colors.shutterFill.copy(alpha = if (isCaptureInProgress) 0.78f else 1.0f)
                    )
                    .clickable(
                        interactionSource = shutterInteraction,
                        indication = null,
                        enabled = !isCaptureInProgress || isTimerCountingDown,
                        onClick = onShutterClick
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (isTimerCountingDown) {
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(colors.onSurfaceChipFilled)
                    )
                }
            }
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
                    .strataPressable(enabled = canFlipCamera, pressedScale = 0.88f) {
                        flipSpinTarget += 180f
                        onFlipCamera()
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_agx_flip_camera),
                    contentDescription = "Switch Camera",
                    tint = if (canFlipCamera) colors.textPrimary else colors.textMuted,
                    modifier = Modifier
                        .size(21.dp)
                        .rotate(iconRotation + flipSpin)
                )
            }
        }
    }
}
