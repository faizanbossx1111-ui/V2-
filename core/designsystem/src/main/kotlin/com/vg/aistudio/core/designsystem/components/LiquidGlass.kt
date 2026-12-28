package com.vg.aistudio.core.designsystem.components

import android.app.ActivityManager
import android.content.Context
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vg.aistudio.core.designsystem.theme.GlassIntensity
import com.vg.aistudio.core.designsystem.theme.GlassMode
import com.vg.aistudio.core.designsystem.theme.LocalGlassConfig
import com.vg.aistudio.core.designsystem.theme.LocalVgPalette

/**
 * Deep iOS-Style Liquid Glass Engine modifier.
 *
 * Optical layer stack:
 * 1. Ambient elevation shadow (skipped on low-RAM / reduced-motion mode for zero jank)
 * 2. Hardware frosted backdrop layer signal on API 31+ capable GPUs (deterministic scrim fallback on API 24–30 or low-RAM)
 * 3. Multi-stop frosted body gradient simulating glass thickness & ambient absorption
 * 4. Crisp top specular highlight glint + soft inner border refraction pass
 * 5. Directional outer luminous rim border
 */
@Composable
fun Modifier.liquidGlass(
    shape: Shape = RoundedCornerShape(20.dp),
    tintColor: Color? = null,
    alpha: Float? = null,
    borderWidth: Dp = 1.dp,
    borderColor: Color? = null,
    elevation: Dp = 8.dp,
    enableBlurOnApi31Plus: Boolean? = null,
    blurRadiusPx: Float? = null
): Modifier {
    val config = LocalGlassConfig.current
    val palette = LocalVgPalette.current
    val context = LocalContext.current
    val isLowRam = remember(context) { isLowRamDevice(context) }

    val resolvedTint = tintColor ?: palette.glassTint
    val baseAlpha = if (palette.isDark) 0.58f else 0.78f
    val computedAlpha = (alpha ?: (baseAlpha + config.intensity.surfaceAlphaDelta)).coerceIn(0.32f, 0.94f)
    val shouldUseBlurMode = enableBlurOnApi31Plus ?: (config.mode == GlassMode.BLUR_LIQUID_GLASS)
    val hardwareBlurActive = shouldUseBlurMode && isHardwareBlurSupported() && !isLowRam && config.glowAndAnimationsEnabled
    val resolvedBlur = blurRadiusPx ?: config.intensity.blurPx

    val intensityFactor = when (config.intensity) {
        GlassIntensity.LOW -> 0.65f
        GlassIntensity.MEDIUM -> 1.0f
        GlassIntensity.HIGH -> 1.35f
    }

    val highlightAlpha = when {
        !config.glowAndAnimationsEnabled -> 0.16f
        palette.isDark -> (config.intensity.glowAlpha + 0.18f).coerceAtMost(0.80f)
        else -> 0.72f
    }

    // Multi-stop optical body fill simulating frosted thickness & ambient top-light scatter
    val bodyBrush = if (hardwareBlurActive) {
        Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = if (palette.isDark) (0.14f * intensityFactor).coerceAtMost(0.28f) else 0.92f),
                resolvedTint.copy(alpha = (computedAlpha - 0.08f).coerceAtLeast(0.28f)),
                resolvedTint.copy(alpha = (computedAlpha + 0.06f).coerceAtMost(0.92f))
            )
        )
    } else {
        // Deterministic multi-layer fallback for API 24–30 and low-RAM GPUs
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = if (palette.isDark) (0.16f * intensityFactor).coerceAtMost(0.26f) else 0.94f),
                resolvedTint.copy(alpha = (computedAlpha + 0.04f).coerceAtMost(0.94f)),
                resolvedTint.copy(alpha = (computedAlpha + 0.14f).coerceAtMost(0.97f))
            )
        )
    }

    val resolvedBorderBrush = if (borderColor != null) {
        Brush.linearGradient(
            colors = listOf(
                borderColor.copy(alpha = (borderColor.alpha * 1.1f).coerceAtMost(1f)),
                borderColor.copy(alpha = borderColor.alpha * 0.45f),
                borderColor.copy(alpha = borderColor.alpha * 0.75f)
            )
        )
    } else {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = if (palette.isDark) 0.34f * intensityFactor.coerceAtMost(1.2f) else 0.95f),
                palette.borderHighlight.copy(alpha = highlightAlpha),
                palette.secondary.copy(alpha = if (config.glowAndAnimationsEnabled) 0.32f else 0.12f)
            )
        )
    }

    val shadowModifier = if (config.glowAndAnimationsEnabled && !isLowRam && elevation > 0.dp) {
        val spotColor = if (palette.isDark) palette.primary.copy(alpha = 0.22f) else Color.Black.copy(alpha = 0.14f)
        val ambientColor = if (palette.isDark) Color.Black.copy(alpha = 0.48f) else palette.secondary.copy(alpha = 0.10f)
        Modifier.shadow(
            elevation = elevation,
            shape = shape,
            clip = false,
            ambientColor = ambientColor,
            spotColor = spotColor
        )
    } else {
        Modifier
    }

    val topGlintColor = if (palette.isDark) {
        Color.White.copy(alpha = (0.20f * intensityFactor).coerceIn(0.10f, 0.34f))
    } else {
        Color.White.copy(alpha = 0.85f)
    }
    val innerRefractionAlpha = if (palette.isDark) 0.10f else 0.45f
    val glintRadiusFactor = (resolvedBlur / 34f).coerceIn(0.5f, 1.2f)

    return this
        .then(shadowModifier)
        .clip(shape)
        .background(brush = bodyBrush, shape = shape)
        .drawWithContent {
            drawContent()
            // Top curved specular sheen simulating overhead light on curved iOS glass
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(topGlintColor, Color.Transparent),
                    startY = 0f,
                    endY = size.height * (0.28f * glintRadiusFactor).coerceAtMost(0.38f)
                )
            )
            // Soft inner border refraction rim
            val inset = 1.25.dp.toPx()
            val cornerPx = 18.dp.toPx()
            if (size.width > inset * 2 && size.height > inset * 2) {
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = innerRefractionAlpha * 1.4f),
                            Color.Transparent,
                            palette.primary.copy(alpha = innerRefractionAlpha * 0.55f)
                        )
                    ),
                    topLeft = Offset(inset, inset),
                    size = Size(size.width - inset * 2f, size.height - inset * 2f),
                    cornerRadius = CornerRadius(cornerPx, cornerPx),
                    style = Stroke(width = 0.85.dp.toPx())
                )
            }
        }
        .border(width = borderWidth, brush = resolvedBorderBrush, shape = shape)
}

/**
 * Provides an ambient RenderEffect blur modifier for background glow orbs (API 31+).
 * Returns an unmodified fallback on API 24–30 so older devices never crash or lag.
 */
fun Modifier.ambientBackdropBlur(radiusPx: Float): Modifier {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        this.graphicsLayer {
            renderEffect = RenderEffect
                .createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
                .asComposeRenderEffect()
        }
    } else {
        this
    }
}

/**
 * Indicates whether hardware RenderEffect blur is supported on the current device (API 31+).
 */
fun isHardwareBlurSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/**
 * Detects memory-constrained devices so Liquid Glass can skip heavy shadows & blur shaders cleanly.
 */
fun isLowRamDevice(context: Context): Boolean {
    return try {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        am?.isLowRamDevice == true
    } catch (_: Throwable) {
        false
    }
}
