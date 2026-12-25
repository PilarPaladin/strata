package com.agxdarkroom.crash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agxdarkroom.MainActivity
import com.agxdarkroom.ui.components.strataPressable
import com.agxdarkroom.ui.components.strataSafeBottomPadding
import com.agxdarkroom.ui.theme.AgxDarkroomTheme
import com.agxdarkroom.ui.theme.StrataTheme
import kotlinx.coroutines.delay
import java.io.File

/**
 * Lightweight, isolated One UI 9 Crash Recovery Screen running in `:crash_recovery`.
 * Presents a plain-English summary, collapsible technical stack trace, and Copy / Restart / Close actions.
 */
class CrashActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val summary = intent.getStringExtra(StrataCrashReporter.EXTRA_SUMMARY)
            ?: "Strata ran into an unexpected error."
        val cause = intent.getStringExtra(StrataCrashReporter.EXTRA_CAUSE)
            ?: "Unknown error"
        val reportPath = intent.getStringExtra(StrataCrashReporter.EXTRA_REPORT_PATH).orEmpty()
        val reportText = intent.getStringExtra(StrataCrashReporter.EXTRA_REPORT_TEXT)
            ?: runCatching {
                if (reportPath.isNotBlank()) File(reportPath).readText() else ""
            }.getOrDefault("")

        setContent {
            AgxDarkroomTheme {
                CrashRecoveryScreen(
                    summary = summary,
                    cause = cause,
                    reportText = reportText.ifBlank { "$summary\n$cause" },
                    onCopyLog = {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText("Strata Crash Log", reportText.ifBlank { "$summary\n$cause" })
                        )
                    },
                    onRestart = {
                        val restart = Intent(this, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        }
                        startActivity(restart)
                        finish()
                    },
                    onClose = {
                        finishAffinity()
                    }
                )
            }
        }
    }
}

@Composable
private fun CrashRecoveryScreen(
    summary: String,
    cause: String,
    reportText: String,
    onCopyLog: () -> Unit,
    onRestart: () -> Unit,
    onClose: () -> Unit
) {
    val colors = StrataTheme.colors
    val shapes = StrataTheme.shapes
    val motion = StrataTheme.motion
    val typography = StrataTheme.typography

    var detailsExpanded by remember { mutableStateOf(false) }
    var copiedFeedback by remember { mutableStateOf(false) }

    LaunchedEffect(copiedFeedback) {
        if (copiedFeedback) {
            delay(2000)
            copiedFeedback = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas)
            .statusBarsPadding()
            .strataSafeBottomPadding(StrataTheme.spacing.viewerBottomBuffer)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Spacer(modifier = Modifier.height(16.dp))

        // Crisp One UI warning badge
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(colors.danger.copy(alpha = 0.16f))
                .border(1.dp, colors.danger.copy(alpha = 0.5f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "!",
                style = typography.sheetTitle.copy(fontSize = 26.sp, fontWeight = FontWeight.Bold),
                color = colors.danger
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Strata ran into an unexpected error",
                style = typography.sheetTitle,
                color = colors.textPrimary,
                textAlign = TextAlign.Center
            )
            Text(
                text = summary,
                style = typography.listKey,
                color = colors.textSecondary,
                textAlign = TextAlign.Center
            )
        }

        // Readable exception cause card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shapes.sheetGroup)
                .background(colors.surfaceSheetGroup)
                .border(0.75.dp, colors.hairlineBorder, shapes.sheetGroup)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "Error cause",
                style = typography.caption,
                color = colors.textSecondary
            )
            Text(
                text = cause,
                style = typography.listValue,
                color = colors.textPrimary
            )
        }

        // Collapsible technical details block
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shapes.sheetGroup)
                .background(colors.surfaceSheetGroup)
                .border(0.75.dp, colors.hairlineBorder, shapes.sheetGroup)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { detailsExpanded = !detailsExpanded }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Technical details",
                    style = typography.listValue,
                    color = colors.textPrimary
                )
                Text(
                    text = if (detailsExpanded) "Hide" else "Show",
                    style = typography.captionTabular,
                    color = colors.accentPrimary
                )
            }

            AnimatedVisibility(
                visible = detailsExpanded,
                enter = fadeIn(motion.mediumTween()) + expandVertically(motion.mediumTween()),
                exit = fadeOut(motion.exitTween()) + shrinkVertically(motion.exitTween())
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .background(colors.surfaceSheet)
                        .verticalScroll(rememberScrollState())
                        .padding(14.dp)
                ) {
                    Text(
                        text = reportText,
                        style = typography.caption.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 16.sp
                        ),
                        color = colors.textSecondary
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Primary CTA: Restart Strata
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .clip(shapes.capsule)
                .background(colors.surfaceChipFilled)
                .strataPressable(pressedScale = 0.96f, onClick = onRestart),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "Restart Strata",
                style = typography.chipLabelActive.copy(fontSize = 15.sp),
                color = colors.onSurfaceChipFilled
            )
        }

        // Secondary Row: Copy Crash Log + Close
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp)
                    .clip(shapes.capsule)
                    .background(colors.surfaceCapsule)
                    .border(0.75.dp, colors.hairlineBorder, shapes.capsule)
                    .strataPressable(pressedScale = 0.95f) {
                        onCopyLog()
                        copiedFeedback = true
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (copiedFeedback) "Copied" else "Copy Crash Log",
                    style = typography.chipLabelActive,
                    color = if (copiedFeedback) colors.accentPrimary else colors.textPrimary
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp)
                    .clip(shapes.capsule)
                    .background(colors.surfaceCapsule)
                    .border(0.75.dp, colors.hairlineBorder, shapes.capsule)
                    .strataPressable(pressedScale = 0.95f, onClick = onClose),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Close",
                    style = typography.chipLabelActive,
                    color = colors.textSecondary
                )
            }
        }
    }
}
