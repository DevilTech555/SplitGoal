package com.splitgoal.app.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.splitgoal.app.network.why
import com.splitgoal.app.theme.Partial
import com.splitgoal.app.theme.Perfect
import com.splitgoal.shared.domain.InstanceStatus
import com.splitgoal.shared.network.ApiException
import kotlin.random.Random

/* ------------------------------------------------------------------ */
/* Idempotency                                                         */
/* ------------------------------------------------------------------ */

private const val HEX_DIGITS = "0123456789abcdef"

/**
 * Generates a fresh idempotency key for mutating API calls.
 *
 * The result is always a **pure RFC 4122 UUID v4** string — 32 lowercase hex digits
 * laid out as `8-4-4-4-12` — so that it deserialises cleanly into the backend's
 * `Option<Uuid>` (Rust `uuid` crate) without any prefix parsing:
 *
 *  - 16 random bytes are drawn from [Random.Default] via [Random.nextBytes].
 *  - Byte 6 has its high nibble forced to `0100` (version 4).
 *  - Byte 8 has its two high bits forced to `10` (RFC 4122 variant).
 *
 * @param prefix Retained for source compatibility with earlier revisions of this
 *  helper that embedded a caller tag in the key. The returned value is **always** a
 *  plain UUID v4 and never contains the prefix; the parameter is intentionally
 *  ignored so existing call sites keep compiling.
 * @return A lowercase UUID v4 string, e.g. `3f1b6c2e-9d44-4a71-8c05-2e7f9b1a0d3c`.
 */
@Suppress("UNUSED_PARAMETER")
fun newIdempotencyKey(prefix: String = "client"): String {
    val bytes = Random.Default.nextBytes(16)
    // Version 4: bits 48..51 == 0100
    bytes[6] = ((bytes[6].toInt() and 0x0F) or 0x40).toByte()
    // Variant RFC 4122: bits 64..65 == 10
    bytes[8] = ((bytes[8].toInt() and 0x3F) or 0x80).toByte()

    val out = StringBuilder(36)
    for (index in bytes.indices) {
        if (index == 4 || index == 6 || index == 8 || index == 10) out.append('-')
        val value = bytes[index].toInt() and 0xFF
        out.append(HEX_DIGITS[value ushr 4])
        out.append(HEX_DIGITS[value and 0x0F])
    }
    return out.toString()
}

/* ------------------------------------------------------------------ */
/* Primitives                                                          */
/* ------------------------------------------------------------------ */

/** A small rounded colour chip, handy for palette / streak previews. */
@Composable
fun Swatch(color: Color, size: Dp = 10.dp) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(percent = 25))
            .background(color),
    )
}

/** Fixed spacer between inline elements. */
@Composable
fun Gap(size: Dp = 8.dp) {
    Spacer(modifier = Modifier.size(size))
}

/** Muted middle-dot separator used between inline metadata. */
@Composable
fun Dot(modifier: Modifier = Modifier) {
    Text(
        text = " · ",
        modifier = modifier,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Small section label with breathing room above and below. */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier.padding(vertical = 8.dp),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/* ------------------------------------------------------------------ */
/* Controls                                                            */
/* ------------------------------------------------------------------ */

/**
 * Full-width primary action.
 *
 * @param busy Renders a spinner and blocks re-entrancy while the underlying call is in flight.
 */
@Composable
fun PrimaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
) {
    Button(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled && !busy,
        shape = RoundedCornerShape(14.dp),
    ) {
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                color = MaterialTheme.colorScheme.onPrimary,
                strokeWidth = 2.dp,
                strokeCap = StrokeCap.Round,
            )
            Gap(10.dp)
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** Bordered, tinted chip that renders an invite code in spaced monospace. */
@Composable
fun InviteCode(code: String, modifier: Modifier = Modifier) {
    val spaced = code.trim().uppercase().chunked(1).joinToString(separator = " ")
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Text(
            text = spaced,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.sp,
        )
    }
}

/** Rounded badge showing a points balance. */
@Composable
fun PointsPill(points: Int, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(percent = 50),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Text(
            text = "$points pts",
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/* ------------------------------------------------------------------ */
/* Streak summary                                                      */
/* ------------------------------------------------------------------ */

/**
 * Compact one-line summary of the streak engine state:
 * current streak, longest streak, available freezes and couple XP.
 */
@Composable
fun StreakHeader(
    currentStreak: Int,
    longestStreak: Int,
    freezes: Int,
    coupleXp: Int,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        tonalElevation = 1.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StreakStat(value = "$currentStreak", label = "streak", modifier = Modifier.weight(1f))
            Dot()
            StreakStat(value = "$longestStreak", label = "best", modifier = Modifier.weight(1f))
            Dot()
            StreakStat(value = "$freezes", label = "freeze", modifier = Modifier.weight(1f))
            Dot()
            StreakStat(value = "$coupleXp", label = "xp", modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun StreakStat(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/* ------------------------------------------------------------------ */
/* Async states                                                        */
/* ------------------------------------------------------------------ */

/** Centered spinner for first-load states. */
@Composable
fun LoadingState(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(strokeWidth = 3.dp, strokeCap = StrokeCap.Round)
    }
}

/** Human-readable failure message plus a retry affordance. */
@Composable
fun ErrorState(error: ApiException, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = error.why(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
        )
        Gap(2.dp)
        TextButton(onClick = onRetry) { Text("Retry") }
    }
}

/* ------------------------------------------------------------------ */
/* Instance check indicator                                            */
/* ------------------------------------------------------------------ */

private data class CheckMarkStyle(
    val background: Color,
    val content: Color,
    val borderColor: Color,
    val borderWidth: Dp,
    val glyph: String,
)

/**
 * Circular indicator for a single daily instance.
 *
 *  - [InstanceStatus.COMPLETED] — filled [Perfect] green with a check.
 *  - [InstanceStatus.PARTIAL]  — amber; filled with a check when [mine], otherwise a
 *    tinted outline carrying a `1`.
 *  - [InstanceStatus.PENDING]  — hollow outline in the scheme outline colour.
 *  - [InstanceStatus.SKIPPED]  — muted outline with an en dash.
 */
@Composable
fun CheckMark(
    status: InstanceStatus,
    mine: Boolean,
    size: Dp = 22.dp,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(percent = 50)

    val style = when (status) {
        InstanceStatus.COMPLETED -> CheckMarkStyle(
            background = Perfect,
            content = Color.White,
            borderColor = Perfect,
            borderWidth = 0.dp,
            glyph = "✓",
        )

        InstanceStatus.PARTIAL -> if (mine) {
            CheckMarkStyle(
                background = Partial,
                content = Color.White,
                borderColor = Partial,
                borderWidth = 1.5.dp,
                glyph = "✓",
            )
        } else {
            CheckMarkStyle(
                background = Partial.copy(alpha = 0.16f),
                content = Partial,
                borderColor = Partial,
                borderWidth = 1.5.dp,
                glyph = "1",
            )
        }

        InstanceStatus.PENDING -> CheckMarkStyle(
            background = Color.Transparent,
            content = scheme.onSurfaceVariant,
            borderColor = scheme.outline,
            borderWidth = 1.5.dp,
            glyph = "·",
        )

        InstanceStatus.SKIPPED -> CheckMarkStyle(
            background = Color.Transparent,
            content = scheme.outlineVariant,
            borderColor = scheme.outlineVariant,
            borderWidth = 1.dp,
            glyph = "–",
        )
    }

    val glyphSize = (size.value * 0.55f).sp

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(style.background, shape)
            .border(style.borderWidth, style.borderColor, shape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = style.glyph,
            color = style.content,
            fontSize = glyphSize,
            lineHeight = glyphSize,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
    }
}
