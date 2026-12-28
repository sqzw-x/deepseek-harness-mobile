package com.labteto.dshmobile.ui.screens.main

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.data.SessionRow
import com.labteto.dshmobile.ui.components.StateDot
import com.labteto.dshmobile.ui.components.StateDotState
import com.labteto.dshmobile.ui.theme.DsTheme

/**
 * Desktop-style status mark for a session row: a spinner for live work, a warning dot for a pending
 * interaction, a green or red dot for an unread completion, and a neutral dot for an idle session.
 * Archived lists pass [showUnread] as false because archived rows suppress both unread and idle
 * marks; the 16dp leading cell stays blank so titles remain aligned.
 */
@Composable
internal fun SessionStatusMark(session: SessionRow, showUnread: Boolean = true) {
    val mark = sessionStatusMarkShown(session, showUnread)
    Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
        when (mark) {
            null -> Unit
            SessionStatusMark.Running, SessionStatusMark.Subagents -> SessionStatusSpinner(Modifier.size(14.dp))
            SessionStatusMark.NeedsYou -> StateDot(StateDotState.Warning, size = 8.dp)
            SessionStatusMark.UnreadDone -> StateDot(StateDotState.Done, size = 8.dp)
            SessionStatusMark.UnreadFailed -> StateDot(StateDotState.Error, size = 8.dp)
            SessionStatusMark.Idle -> StateDot(StateDotState.Idle, size = 8.dp)
        }
    }
}

/** The desktop ongoing loader: a faint track and a rotating arc, on a 1.4s linear turn. */
@Composable
private fun SessionStatusSpinner(modifier: Modifier = Modifier) {
    val color = DsTheme.colors.labelTertiary
    val transition = rememberInfiniteTransition(label = "sessionStatusSpinner")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "sessionStatusSpinnerAngle",
    )
    Canvas(modifier) {
        val inset = size.minDimension / 16f
        val stroke = size.minDimension / 12f
        val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
        drawArc(
            color = color.copy(alpha = 0.25f),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = stroke),
        )
        rotate(angle) {
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = 250f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
    }
}
