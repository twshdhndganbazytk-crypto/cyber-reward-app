package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.LeaderboardEntry
import com.example.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class PodiumTierPalette(
    val primary: Color,
    val light: Color,
    val dark: Color,
    val medallionBg: Color,
    val pedestalGradient: List<Color>,
    val borderBrush: Brush,
    val badgeBg: Brush,
    val rankTitle: String
)

private fun paletteForRank(rank: Int): PodiumTierPalette = when (rank) {
    1 -> PodiumTierPalette(
        primary = Color(0xFFD4AF37),
        light = Color(0xFFFFF0B8),
        dark = Color(0xFF9A7418),
        medallionBg = Color(0xFF231C0D),
        pedestalGradient = listOf(
            Color(0xFF5A4516),
            Color(0xFF33260D),
            Color(0xFF17120A)
        ),
        borderBrush = Brush.linearGradient(
            listOf(Color(0xFFFFF0B8), Color(0xFFD4AF37), Color(0xFF9A7418))
        ),
        badgeBg = Brush.linearGradient(
            listOf(Color(0xFFFFF2C2), Color(0xFFD4AF37), Color(0xFFB38620))
        ),
        rankTitle = "قهرمان"
    )
    2 -> PodiumTierPalette(
        primary = Color(0xFFCBD5E1),
        light = Color(0xFFF1F5F9),
        dark = Color(0xFF64748B),
        medallionBg = Color(0xFF191F28),
        pedestalGradient = listOf(
            Color(0xFF3C4655),
            Color(0xFF222832),
            Color(0xFF11141A)
        ),
        borderBrush = Brush.linearGradient(
            listOf(Color(0xFFF8FAFC), Color(0xFFCBD5E1), Color(0xFF64748B))
        ),
        badgeBg = Brush.linearGradient(
            listOf(Color(0xFFF8FAFC), Color(0xFFCBD5E1), Color(0xFF94A3B8))
        ),
        rankTitle = "نایب‌قهرمان"
    )
    else -> PodiumTierPalette(
        primary = Color(0xFFC98B56),
        light = Color(0xFFF0C69E),
        dark = Color(0xFF7C4D27),
        medallionBg = Color(0xFF221710),
        pedestalGradient = listOf(
            Color(0xFF4A311D),
            Color(0xFF2A1B11),
            Color(0xFF140D09)
        ),
        borderBrush = Brush.linearGradient(
            listOf(Color(0xFFF3CFA9), Color(0xFFC98B56), Color(0xFF7C4D27))
        ),
        badgeBg = Brush.linearGradient(
            listOf(Color(0xFFF4D2AE), Color(0xFFC98B56), Color(0xFF9B6334))
        ),
        rankTitle = "مقام سوم"
    )
}

/**
 * Extracts separated initials so Persian letters never join via cursive shaping
 * into unintended words (e.g., "مجتبی کاوری" becomes ("م", "ک") instead of "مک").
 */
private fun extractInitials(displayName: String): List<String> {
    val parts = displayName.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    if (parts.isEmpty()) return listOf("★")
    if (parts.size == 1) return listOf(parts.first().take(1))
    return listOf(parts.first().take(1), parts.last().take(1))
}

/**
 * Championship-grade spotlight podium for «نفرات برتر دوره» (Top 3 Champions).
 * Features stage spotlights, custom vector royal crown, glowing avatar medallions,
 * crisp score pills (so Persian zero is unmistakable), and 3D beveled metallic pedestals.
 */
@Composable
fun ChampionshipPodiumSection(
    topThree: List<LeaderboardEntry>,
    modifier: Modifier = Modifier
) {
    val rise1 = remember { Animatable(0.75f) }
    val rise2 = remember { Animatable(0.75f) }
    val rise3 = remember { Animatable(0.75f) }
    val contentAlpha = remember { Animatable(0f) }

    LaunchedEffect(topThree) {
        contentAlpha.snapTo(0f)
        rise1.snapTo(0.75f)
        rise2.snapTo(0.75f)
        rise3.snapTo(0.75f)
        launch { contentAlpha.animateTo(1f, tween(360, easing = FastOutSlowInEasing)) }
        launch { rise1.animateTo(1f, spring(dampingRatio = 0.68f, stiffness = 260f)) }
        launch {
            delay(80)
            rise2.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 260f))
        }
        launch {
            delay(140)
            rise3.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 260f))
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "championship_podium_fx")
    val crownBobY by infiniteTransition.animateFloat(
        initialValue = -2.5f,
        targetValue = 2.5f,
        animationSpec = infiniteRepeatable(
            animation = tween(1900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "crown_bob"
    )
    val glowPulse by infiniteTransition.animateFloat(
        initialValue = 0.75f,
        targetValue = 1.1f,
        animationSpec = infiniteRepeatable(
            animation = tween(2200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "halo_pulse"
    )
    val sheenSweep by infiniteTransition.animateFloat(
        initialValue = -0.6f,
        targetValue = 1.7f,
        animationSpec = infiniteRepeatable(
            animation = tween(3600, delayMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "gold_pedestal_sheen"
    )

    val stageShape = RoundedCornerShape(26.dp)
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val silverHaloX = if (isRtl) 0.82f else 0.18f
    val bronzeHaloX = if (isRtl) 0.18f else 0.82f

    Box(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 600.dp)
            .shadow(
                elevation = 16.dp,
                shape = stageShape,
                ambientColor = GoldAccent.copy(alpha = 0.28f),
                spotColor = GoldAccent.copy(alpha = 0.28f)
            )
            .clip(stageShape)
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF1F1A10), Color(0xFF111013), Color(0xFF0B0A0C))
                )
            )
            .border(
                width = 1.4.dp,
                brush = Brush.linearGradient(
                    listOf(
                        GoldLight.copy(alpha = 0.85f),
                        GoldAccent.copy(alpha = 0.35f),
                        GoldDark.copy(alpha = 0.55f),
                        GoldLight.copy(alpha = 0.5f)
                    )
                ),
                shape = stageShape
            )
            .clipToBounds()
            .testTag("leaderboard_podium_card")
    ) {
        // Dramatic Stage Spotlights & Ambient Dust Sparkles
        Canvas(modifier = Modifier.matchParentSize()) {
            // Central spotlight beam cone down onto Rank #1
            val beamPath = Path().apply {
                moveTo(size.width * 0.34f, 0f)
                lineTo(size.width * 0.66f, 0f)
                lineTo(size.width * 0.86f, size.height)
                lineTo(size.width * 0.14f, size.height)
                close()
            }
            drawPath(
                path = beamPath,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        GoldLight.copy(alpha = 0.14f * glowPulse),
                        GoldAccent.copy(alpha = 0.055f),
                        Color.Transparent
                    ),
                    startY = 0f,
                    endY = size.height * 0.94f
                )
            )

            // Twin delicate angled side beams converging slightly toward stage center
            val leftSideBeam = Path().apply {
                moveTo(0f, 0f)
                lineTo(size.width * 0.18f, 0f)
                lineTo(size.width * 0.42f, size.height)
                lineTo(size.width * 0.05f, size.height)
                close()
            }
            drawPath(
                path = leftSideBeam,
                brush = Brush.verticalGradient(
                    listOf(
                        GoldLight.copy(alpha = 0.045f),
                        Color.Transparent
                    )
                )
            )
            val rightSideBeam = Path().apply {
                moveTo(size.width * 0.82f, 0f)
                lineTo(size.width, 0f)
                lineTo(size.width * 0.95f, size.height)
                lineTo(size.width * 0.58f, size.height)
                close()
            }
            drawPath(
                path = rightSideBeam,
                brush = Brush.verticalGradient(
                    listOf(
                        GoldLight.copy(alpha = 0.045f),
                        Color.Transparent
                    )
                )
            )

            // Center radial crown halo
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        GoldAccent.copy(alpha = 0.22f * glowPulse),
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.5f, size.height * 0.36f),
                    radius = size.width * 0.38f
                ),
                center = Offset(size.width * 0.5f, size.height * 0.36f),
                radius = size.width * 0.38f
            )

            // Flank subtle halos aligned correctly with RTL/LTR podium order (#2 Silver, #3 Bronze)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFFCBD5E1).copy(alpha = 0.12f), Color.Transparent),
                    center = Offset(size.width * silverHaloX, size.height * 0.56f),
                    radius = size.width * 0.24f
                ),
                center = Offset(size.width * silverHaloX, size.height * 0.56f),
                radius = size.width * 0.24f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFFC98B56).copy(alpha = 0.12f), Color.Transparent),
                    center = Offset(size.width * bronzeHaloX, size.height * 0.60f),
                    radius = size.width * 0.24f
                ),
                center = Offset(size.width * bronzeHaloX, size.height * 0.60f),
                radius = size.width * 0.24f
            )

            // Crisp micro champagne-gold sparkles
            val sparkles = listOf(
                Triple(0.11f, 0.18f, 2.2f),
                Triple(0.24f, 0.29f, 1.5f),
                Triple(0.39f, 0.15f, 1.7f),
                Triple(0.61f, 0.14f, 1.8f),
                Triple(0.76f, 0.27f, 1.6f),
                Triple(0.89f, 0.19f, 2.1f),
                Triple(0.08f, 0.42f, 1.4f),
                Triple(0.92f, 0.44f, 1.5f)
            )
            sparkles.forEachIndexed { idx, (xf, yf, r) ->
                val a = if (idx % 2 == 0) 0.52f * glowPulse else 0.35f
                drawCircle(
                    color = GoldLight.copy(alpha = a.coerceIn(0.15f, 0.72f)),
                    radius = r.dp.toPx(),
                    center = Offset(size.width * xf, size.height * yf)
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 18.dp, start = 12.dp, end = 12.dp, bottom = 0.dp)
                .graphicsLayer { alpha = contentAlpha.value },
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Luxury Championship Header with Flanking Gold Hairlines
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(1.dp)
                        .background(
                            Brush.horizontalGradient(
                                listOf(Color.Transparent, GoldAccent.copy(alpha = 0.65f))
                            )
                        )
                )
                Surface(
                    shape = CircleShape,
                    color = GoldAccent.copy(alpha = 0.13f),
                    border = BorderStroke(1.dp, GoldAccent.copy(alpha = 0.55f)),
                    modifier = Modifier.padding(horizontal = 10.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.EmojiEvents,
                            contentDescription = null,
                            tint = GoldLight,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "نفرات برتر دوره",
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.Black,
                                fontSize = 14.5.sp
                            ),
                            color = GoldLight,
                            maxLines = 1
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(1.dp)
                        .background(
                            Brush.horizontalGradient(
                                listOf(GoldAccent.copy(alpha = 0.65f), Color.Transparent)
                            )
                        )
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "سکوهای افتخار و برترین امتیازهای این دوره",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary.copy(alpha = 0.9f),
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Three Stepped Championship Columns (2nd - 1st - 3rd)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                if (topThree.size > 1) {
                    ChampionPodiumColumn(
                        entry = topThree[1],
                        rank = 2,
                        pedestalHeight = 82.dp,
                        medallionSize = 54.dp,
                        riseProgress = rise2.value,
                        isChampion = false,
                        crownBobY = 0f,
                        sheenProgress = -1f,
                        glowPulse = glowPulse,
                        modifier = Modifier.weight(1f)
                    )
                }

                if (topThree.isNotEmpty()) {
                    ChampionPodiumColumn(
                        entry = topThree[0],
                        rank = 1,
                        pedestalHeight = 112.dp,
                        medallionSize = 68.dp,
                        riseProgress = rise1.value,
                        isChampion = true,
                        crownBobY = crownBobY,
                        sheenProgress = sheenSweep,
                        glowPulse = glowPulse,
                        modifier = Modifier.weight(1.16f)
                    )
                }

                if (topThree.size > 2) {
                    ChampionPodiumColumn(
                        entry = topThree[2],
                        rank = 3,
                        pedestalHeight = 64.dp,
                        medallionSize = 52.dp,
                        riseProgress = rise3.value,
                        isChampion = false,
                        crownBobY = 0f,
                        sheenProgress = -1f,
                        glowPulse = glowPulse,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Anchored Metallic Stage Floor Rail aligned with RTL/LTR podium order
            val floorRailColors = if (isRtl) {
                listOf(
                    Color(0xFFC98B56).copy(alpha = 0.45f),
                    GoldAccent.copy(alpha = 0.90f),
                    Color(0xFFCBD5E1).copy(alpha = 0.45f)
                )
            } else {
                listOf(
                    Color(0xFFCBD5E1).copy(alpha = 0.45f),
                    GoldAccent.copy(alpha = 0.90f),
                    Color(0xFFC98B56).copy(alpha = 0.45f)
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .background(Brush.horizontalGradient(floorRailColors))
            )
        }
    }
}

@Composable
private fun ChampionPodiumColumn(
    entry: LeaderboardEntry,
    rank: Int,
    pedestalHeight: Dp,
    medallionSize: Dp,
    riseProgress: Float,
    isChampion: Boolean,
    crownBobY: Float,
    sheenProgress: Float,
    glowPulse: Float,
    modifier: Modifier = Modifier
) {
    val palette = remember(rank) { paletteForRank(rank) }
    val initials = remember(entry.displayName) { extractInitials(entry.displayName) }
    val rankPersian = remember(entry.rank) { entry.rank.toPersianDigits() }
    val scoreText = remember(entry.totalScore) { "${formatNumberPersian(entry.totalScore)} امتیاز" }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .semantics(mergeDescendants = true) {}
            .testTag("leaderboard_podium_rank_$rank")
            .graphicsLayer {
                translationY = (1f - riseProgress) * 28.dp.toPx()
            }
    ) {
        // Floating Royal Crown strictly above #1 Champion
        if (isChampion) {
            Box(
                modifier = Modifier
                    .size(34.dp, 24.dp)
                    .offset(y = crownBobY.dp),
                contentAlignment = Alignment.Center
            ) {
                RoyalCrownCanvas(modifier = Modifier.fillMaxSize(), glowAlpha = 0.55f * glowPulse)
            }
            Spacer(modifier = Modifier.height(2.dp))
        } else {
            Spacer(modifier = Modifier.height(10.dp))
        }

        // Glowing Avatar Medallion with Overlapping Rank Jewel
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(medallionSize + 14.dp)
        ) {
            // Soft radiant aura behind medallion
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            palette.primary.copy(alpha = if (isChampion) 0.42f * glowPulse else 0.22f),
                            Color.Transparent
                        )
                    )
                )
            }

            // Inner metallic ring & separated Persian initials monogram (no accidental ligature joining)
            Box(
                modifier = Modifier
                    .size(medallionSize)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            listOf(palette.dark.copy(alpha = 0.42f), palette.medallionBg)
                        )
                    )
                    .border(
                        width = if (isChampion) 2.8.dp else 2.dp,
                        brush = palette.borderBrush,
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    initials.forEachIndexed { index, letter ->
                        if (index > 0) {
                            Box(
                                modifier = Modifier
                                    .size(if (isChampion) 3.dp else 2.5.dp)
                                    .clip(CircleShape)
                                    .background(palette.primary.copy(alpha = 0.72f))
                            )
                        }
                        Text(
                            text = letter,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Black,
                                fontSize = if (isChampion) 20.sp else 16.sp
                            ),
                            color = palette.light,
                            maxLines = 1
                        )
                    }
                }
            }

            // Pinned Bottom Rank Jewel Badge
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .size(if (isChampion) 24.dp else 21.dp)
                    .clip(CircleShape)
                    .background(palette.badgeBg)
                    .border(1.4.dp, ObsidianBlack, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = rankPersian,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Black,
                        fontSize = if (isChampion) 12.sp else 10.5.sp
                    ),
                    color = ObsidianBlack
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Participant Display Name
        Text(
            text = entry.displayName,
            style = MaterialTheme.typography.labelLarge.copy(
                fontWeight = if (isChampion) FontWeight.Black else FontWeight.Bold,
                fontSize = if (isChampion) 13.sp else 12.sp
            ),
            color = if (isChampion) WarmWhite else WarmWhite.copy(alpha = 0.92f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 2.dp)
        )

        Spacer(modifier = Modifier.height(5.dp))

        // High-contrast Score Pill (ensures Persian zero '۰ امتیاز' is super clear & never looks like a dot)
        Surface(
            shape = CircleShape,
            color = ObsidianBlack.copy(alpha = 0.78f),
            border = BorderStroke(
                width = 1.dp,
                color = palette.primary.copy(alpha = if (isChampion) 0.78f else 0.50f)
            )
        ) {
            Text(
                text = scoreText,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Black,
                    fontSize = if (isChampion) 12.sp else 11.sp
                ),
                color = palette.light,
                maxLines = 1,
                modifier = Modifier.padding(
                    horizontal = if (isChampion) 10.dp else 8.dp,
                    vertical = 3.5.dp
                )
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Sculpted 3D Beveled Metallic Pedestal
        val pedestalShape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(pedestalHeight)
                .clip(pedestalShape)
                .background(Brush.verticalGradient(palette.pedestalGradient))
                .border(
                    width = if (isChampion) 1.5.dp else 1.dp,
                    brush = palette.borderBrush,
                    shape = pedestalShape
                )
                .clipToBounds()
        ) {
            // Subtle shimmer sweep across #1 Champion gold pedestal
            if (isChampion && sheenProgress >= -0.5f) {
                Canvas(modifier = Modifier.matchParentSize()) {
                    val x = size.width * sheenProgress
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color.White.copy(alpha = 0.14f),
                                GoldLight.copy(alpha = 0.18f),
                                Color.Transparent
                            ),
                            start = Offset(x - size.width * 0.35f, 0f),
                            end = Offset(x + size.width * 0.35f, size.height)
                        )
                    )
                }
            }

            // Crisp bright 3D top metallic bevel lip
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                palette.primary.copy(alpha = 0.35f),
                                palette.light,
                                palette.primary.copy(alpha = 0.35f)
                            )
                        )
                    )
            )

            // Pedestal engraved numeral + prestigious rank title
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(top = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "#$rankPersian",
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.Black,
                        fontSize = if (isChampion) 26.sp else 20.sp
                    ),
                    color = palette.light
                )
                Text(
                    text = if (entry.isCurrentUser) "${palette.rankTitle} • شما" else palette.rankTitle,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = if (isChampion) 11.sp else 9.5.sp
                    ),
                    color = palette.primary.copy(alpha = 0.94f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun RoyalCrownCanvas(
    modifier: Modifier = Modifier,
    glowAlpha: Float = 0.5f
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height

        // Soft warm glow behind the crown
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xFFFFE58A).copy(alpha = glowAlpha), Color.Transparent),
                center = Offset(w * 0.5f, h * 0.52f),
                radius = w * 0.58f
            ),
            center = Offset(w * 0.5f, h * 0.52f),
            radius = w * 0.58f
        )

        val crownPath = Path().apply {
            moveTo(w * 0.12f, h * 0.86f)
            lineTo(w * 0.05f, h * 0.30f)
            lineTo(w * 0.32f, h * 0.58f)
            lineTo(w * 0.50f, h * 0.14f)
            lineTo(w * 0.68f, h * 0.58f)
            lineTo(w * 0.95f, h * 0.30f)
            lineTo(w * 0.88f, h * 0.86f)
            close()
        }
        drawPath(
            path = crownPath,
            brush = Brush.verticalGradient(
                listOf(Color(0xFFFFF4C4), Color(0xFFD4AF37), Color(0xFF9A7418))
            )
        )

        // Bright crown jewel pearls on the 3 peaks
        drawCircle(Color(0xFFFFFBEB), radius = h * 0.085f, center = Offset(w * 0.05f, h * 0.28f))
        drawCircle(Color(0xFFFFFBEB), radius = h * 0.105f, center = Offset(w * 0.50f, h * 0.12f))
        drawCircle(Color(0xFFFFFBEB), radius = h * 0.085f, center = Offset(w * 0.95f, h * 0.28f))

        // Base rim highlight line
        drawLine(
            color = Color(0xFFFFF4C4).copy(alpha = 0.85f),
            start = Offset(w * 0.16f, h * 0.78f),
            end = Offset(w * 0.84f, h * 0.78f),
            strokeWidth = 1.4.dp.toPx()
        )
    }
}
