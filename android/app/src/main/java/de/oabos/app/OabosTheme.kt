package de.oabos.app

import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val colors = darkColorScheme(
    primary = Color(0xFF57CC99),
    onPrimary = Color(0xFF04281A),
    primaryContainer = Color(0xFF214D3A),
    onPrimaryContainer = Color(0xFFB3F5D0),
    secondary = Color(0xFFB4D3C1),
    secondaryContainer = Color(0xFF263E33),
    onSecondaryContainer = Color(0xFFCBEAD8),
    tertiary = Color(0xFFFFD39B),
    background = Color(0xFF0A0A0A),
    onBackground = Color(0xFFFAFAFA),
    surface = Color(0xFF121212),
    onSurface = Color(0xFFFAFAFA),
    surfaceVariant = Color(0xFF222222),
    onSurfaceVariant = Color(0xFFA3A3A3),
    surfaceContainer = Color(0xFF1A1A1A),
    surfaceContainerHigh = Color(0xFF222222),
    surfaceContainerHighest = Color(0xFF2C2C2C),
    outline = Color(0xFF737373),
    outlineVariant = Color(0xFF333333),
    errorContainer = Color(0xFF4A2926),
    onErrorContainer = Color(0xFFFFDAD5),
)

private val defaultTypography = Typography()
private val typography = with(defaultTypography) {
    copy(
        displaySmall = displaySmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-1.4).sp),
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.4).sp),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.35).sp),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold, lineHeight = 22.sp),
        labelMedium = labelMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    )
}

@Composable
internal fun OabosTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, typography = typography, content = content)
}

@Composable
internal fun BrandMark(size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier.size(size).background(colorResource(R.color.oabos_mark_background), RoundedCornerShape(24)),
        contentAlignment = Alignment.Center,
    ) {
        Image(painterResource(R.drawable.oabos_mark), contentDescription = null, Modifier.fillMaxSize())
    }
}

@Composable
internal fun BrandWordmark(modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        BrandMark(34.dp)
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
internal fun AppLoader() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            BrandMark(68.dp)
            Text("Opening your library", style = MaterialTheme.typography.titleMedium)
            LoadingPulse(MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
internal fun LoadingPulse(color: Color, modifier: Modifier = Modifier) {
    val pulse = rememberInfiniteTransition(label = "Loading pulse")
    Row(
        modifier.progressSemantics().height(18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        repeat(3) { index ->
            val height by pulse.animateFloat(
                initialValue = .4f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = keyframes {
                        durationMillis = 1100
                        .4f at 0
                        1f at 220
                        .4f at 500
                        .4f at 1100
                    },
                    initialStartOffset = StartOffset(index * 130),
                ),
                label = "Loading segment ${index + 1}",
            )
            Box(
                Modifier.width(4.dp).height(15.dp).graphicsLayer { scaleY = height }
                    .background(color, RoundedCornerShape(50)),
            )
        }
    }
}

@Composable
internal fun Modifier.pressScale(source: MutableInteractionSource, pressedScale: Float = .96f): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) pressedScale else 1f,
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium), label = "Press scale")
    return graphicsLayer { scaleX = scale; scaleY = scale }
}

@OptIn(ExperimentalFoundationApi::class)
internal fun Modifier.oabosClickable(
    enabled: Boolean = true, pressedScale: Float = .98f,
    onLongClick: (() -> Unit)? = null, onClick: () -> Unit,
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val feedback = pressScale(source, pressedScale)
    val indication = LocalIndication.current
    if (onLongClick == null) {
        feedback.clickable(source, indication, enabled, role = Role.Button, onClick = onClick)
    } else {
        feedback.combinedClickable(source, indication, enabled, role = Role.Button,
            onLongClickLabel = "Select for batch download", onLongClick = onLongClick, onClick = onClick)
    }
}

@Composable
internal fun PrimaryButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Button(onClick, modifier.pressScale(source), enabled, shape = RoundedCornerShape(12.dp),
        interactionSource = source, content = content)
}

@Composable
internal fun ActionButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    TextButton(onClick, modifier.pressScale(source), enabled, interactionSource = source, content = content)
}

@Composable
internal fun ToolButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    IconButton(onClick, modifier.pressScale(source), enabled, interactionSource = source, content = content)
}
