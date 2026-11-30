package com.nishith.usageguard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nishith.usageguard.GuardPrefs
import com.nishith.usageguard.GuardService
import com.nishith.usageguard.formatDuration
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/** Ticks once a second so pause countdowns stay current. */
@Composable
private fun rememberNow(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }
    return now
}

private fun minutes(ms: Long) = "${(ms / 60_000L).coerceAtLeast(0)} min"

/**
 * The guard's status with Pause / Resume. There is no off switch: a pause always ends by
 * itself, has a daily budget, and takes 30 seconds and a reason to start.
 */
@Composable
fun PauseCard(prefs: GuardPrefs, onChanged: () -> Unit = {}) {
    val ctx = LocalContext.current
    val now = rememberNow()
    var asking by remember { mutableStateOf(false) }
    val paused = prefs.isPaused(now)
    val left = prefs.pauseLeftTodayMs(now)

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(if (paused) Color(0xFFFCEBDD) else Color.White)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (paused) {
            val back = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(prefs.pausedUntil))
            Text("Paused · back on at $back", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = C.AccentText)
            Text(
                "${minutes(prefs.pausedUntil - now + 59_999)} left. New limits are off for now, " +
                    "but apps already cooling down stay locked. The guard switches back on by itself.",
                fontSize = 13.sp, color = C.Ink, lineHeight = 18.sp,
            )
            Button(
                onClick = { GuardService.resume(ctx); onChanged() },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = C.Ink, contentColor = Color.White),
            ) { Text("Resume now", fontWeight = FontWeight.SemiBold) }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LabelBlock(
                    "Guard on",
                    "Tracking app time and enforcing cooldowns",
                    Modifier.weight(1f),
                )
            }
            OutlinedButton(
                onClick = { asking = true },
                enabled = left >= 60_000L,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(
                    if (left >= 60_000L) "Pause for a while" else "No pause left today",
                    color = if (left >= 60_000L) C.Ink else C.Muted,
                    fontWeight = FontWeight.Medium,
                )
            }
            Text(
                "${minutes(left)} of pause left today · resets at midnight",
                fontSize = 12.sp, color = C.Muted,
            )
        }
    }

    if (asking) {
        PauseDialog(
            prefs = prefs,
            onDismiss = { asking = false },
            onPaused = {
                asking = false
                GuardService.start(ctx) // refreshes the notification to show the pause
                onChanged()
            },
        )
    }
}

/** Choose a length, say why, and wait 30 seconds. The wait is the point: the urge often passes. */
@Composable
private fun PauseDialog(prefs: GuardPrefs, onDismiss: () -> Unit, onPaused: () -> Unit) {
    val now = rememberNow()
    val openedAt = remember { System.currentTimeMillis() }
    val waitLeft = (GuardPrefs.PAUSE_WAIT_SEC - ((now - openedAt) / 1000).toInt()).coerceAtLeast(0)
    val leftMin = (prefs.pauseLeftTodayMs(now) / 60_000L).toInt()
    var choice by remember { mutableIntStateOf(GuardPrefs.PAUSE_OPTIONS.firstOrNull { it <= leftMin } ?: leftMin) }
    var reason by remember { mutableStateOf("") }
    val ready = waitLeft == 0 && reason.trim().length >= 3 && choice >= 1

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color.White,
        title = { Text("Pause the guard?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(
                    "Limits stop for a while, then the guard switches back on by itself. " +
                        "You have $leftMin min of pause left today.",
                    fontSize = 14.sp, color = C.Muted, lineHeight = 19.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val options = (GuardPrefs.PAUSE_OPTIONS.filter { it <= leftMin } +
                        listOfNotNull(leftMin.takeIf { it >= 1 && it !in GuardPrefs.PAUSE_OPTIONS && it < GuardPrefs.PAUSE_OPTIONS.max() }))
                        .distinct().sorted()
                    options.forEach { m ->
                        val selected = m == choice
                        Box(
                            Modifier
                                .weight(1f)
                                .height(44.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (selected) C.Ink else Color.White)
                                .border(1.dp, if (selected) C.Ink else Color(0xFFE2E1DC), RoundedCornerShape(12.dp))
                                .clickable { choice = m },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("$m min", color = if (selected) Color.White else C.Ink, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it.take(120) },
                    label = { Text("Why are you pausing?") },
                    placeholder = { Text("e.g. bored, work call, watching a recipe") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = searchColors(),
                )
                Text(
                    if (waitLeft > 0) "Take a breath. You can pause in ${waitLeft}s."
                    else "Apps already cooling down will stay locked.",
                    fontSize = 13.sp,
                    color = if (waitLeft > 0) C.AccentText else C.Muted,
                    fontWeight = if (waitLeft > 0) FontWeight.SemiBold else FontWeight.Normal,
                    textAlign = TextAlign.Start,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = ready,
                onClick = { if (prefs.startPause(choice, reason.trim()) > 0) onPaused() else onDismiss() },
            ) {
                Text(
                    if (waitLeft > 0) "Pause (${waitLeft}s)" else "Pause for $choice min",
                    fontWeight = FontWeight.Bold,
                    color = if (ready) C.Ink else C.Muted,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Keep the guard on", color = C.Green, fontWeight = FontWeight.SemiBold) }
        },
    )
}

/** "1h 12m in limited apps while paused today · paused 3 times", or null if no pauses today. */
fun pausedSummary(prefs: GuardPrefs): String? {
    val count = prefs.pauseCountToday()
    if (count == 0) return null
    val used = prefs.pausedUsageTodayMs()
    return "${formatDuration(used)} in limited apps while paused · paused $count time${if (count == 1) "" else "s"} today"
}
