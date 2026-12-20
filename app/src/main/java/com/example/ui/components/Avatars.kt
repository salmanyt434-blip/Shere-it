package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Diamond
import androidx.compose.material.icons.rounded.Eco
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Pets
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

data class AvatarSpec(
    val id: Int,
    val label: String,
    val startColor: Color,
    val endColor: Color,
    val icon: ImageVector
)

/**
 * 10 original BeamDrop avatar options. Zero copied third-party art.
 */
object BeamDropAvatars {
    val all: List<AvatarSpec> = listOf(
        AvatarSpec(0, "Sky Bolt", Color(0xFF1F6BFF), Color(0xFF56A8FF), Icons.Rounded.Bolt),
        AvatarSpec(1, "Lagoon", Color(0xFF0D9488), Color(0xFF2DD4BF), Icons.Rounded.WaterDrop),
        AvatarSpec(2, "Ember", Color(0xFFEA580C), Color(0xFFFB923C), Icons.Rounded.LocalFireDepartment),
        AvatarSpec(3, "Forest", Color(0xFF15803D), Color(0xFF4ADE80), Icons.Rounded.Eco),
        AvatarSpec(4, "Indigo", Color(0xFF4F46E5), Color(0xFF818CF8), Icons.Rounded.AutoAwesome),
        AvatarSpec(5, "Berry", Color(0xFFBE185D), Color(0xFFF472B6), Icons.Rounded.Diamond),
        AvatarSpec(6, "Orbit", Color(0xFF0369A1), Color(0xFF38BDF8), Icons.Rounded.Public),
        AvatarSpec(7, "Amber", Color(0xFFB45309), Color(0xFFFBBF24), Icons.Rounded.Explore),
        AvatarSpec(8, "Slate", Color(0xFF334155), Color(0xFF64748B), Icons.Rounded.Cloud),
        AvatarSpec(9, "Coral", Color(0xFFE11D48), Color(0xFFFB7185), Icons.Rounded.Pets),
    )

    fun byId(id: Int): AvatarSpec = all.getOrElse(id) { all.first() }
}

@Composable
fun UserAvatar(
    avatarId: Int,
    size: Dp = 48.dp,
    selected: Boolean = false,
    modifier: Modifier = Modifier
) {
    val spec = BeamDropAvatars.byId(avatarId)
    val ringColor = MaterialTheme.colorScheme.primary
    Box(
        modifier = modifier
            .size(size)
            .then(
                if (selected) Modifier.border(3.dp, ringColor, CircleShape)
                else Modifier
            )
            .clip(CircleShape)
            .background(
                Brush.linearGradient(
                    colors = listOf(spec.startColor, spec.endColor),
                    start = Offset.Zero,
                    end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = spec.icon,
            contentDescription = spec.label,
            tint = Color.White,
            modifier = Modifier.size(size * 0.52f)
        )
    }
}

/**
 * Original geometric BeamDrop brand mark matching the adaptive launcher icon.
 */
@Composable
fun BeamDropLogo(
    size: Dp = 40.dp,
    modifier: Modifier = Modifier
) {
    val bgStart = Color(0xFF1F6BFF)
    val bgEnd = Color(0xFF1A56E8)
    val arrowPrimary = Color.White
    val arrowSecondary = Color(0xFFD6F4FF)

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(Brush.linearGradient(listOf(bgStart, bgEnd))),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(size * 0.64f)) {
            val w = this.size.width
            val h = this.size.height
            val strokeW = w * 0.145f

            // Outer subtle rings
            drawArc(
                color = arrowPrimary,
                startAngle = 125f,
                sweepAngle = 125f,
                useCenter = false,
                topLeft = Offset(w * 0.04f, h * 0.04f),
                size = androidx.compose.ui.geometry.Size(w * 0.92f, h * 0.92f),
                style = Stroke(width = strokeW * 0.68f, cap = StrokeCap.Round)
            )
            drawArc(
                color = arrowSecondary,
                startAngle = -55f,
                sweepAngle = 125f,
                useCenter = false,
                topLeft = Offset(w * 0.04f, h * 0.04f),
                size = androidx.compose.ui.geometry.Size(w * 0.92f, h * 0.92f),
                style = Stroke(width = strokeW * 0.68f, cap = StrokeCap.Round)
            )

            // Top right-pointing arrow
            drawLine(
                color = arrowPrimary,
                start = Offset(w * 0.25f, h * 0.34f),
                end = Offset(w * 0.72f, h * 0.34f),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )
            drawLine(
                color = arrowPrimary,
                start = Offset(w * 0.56f, h * 0.20f),
                end = Offset(w * 0.72f, h * 0.34f),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )
            drawLine(
                color = arrowPrimary,
                start = Offset(w * 0.56f, h * 0.46f),
                end = Offset(w * 0.72f, h * 0.34f),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )

            // Bottom left-pointing arrow
            drawLine(
                color = arrowSecondary,
                start = Offset(w * 0.75f, h * 0.66f),
                end = Offset(w * 0.28f, h * 0.66f),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )
            drawLine(
                color = arrowSecondary,
                start = Offset(w * 0.44f, h * 0.54f),
                end = Offset(w * 0.28f, h * 0.66f),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )
            drawLine(
                color = arrowSecondary,
                start = Offset(w * 0.44f, h * 0.80f),
                end = Offset(w * 0.28f, h * 0.66f),
                strokeWidth = strokeW,
                cap = StrokeCap.Round
            )
        }
    }
}
