package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val HomeLinkDarkColorScheme = darkColorScheme(
  primary = SignalCyan,
  onPrimary = OnSignalCyan,
  primaryContainer = SignalCyanDim,
  onPrimaryContainer = SignalCyan,
  secondary = ElectricMint,
  onSecondary = OnSignalCyan,
  secondaryContainer = ElectricMintDim,
  onSecondaryContainer = ElectricMint,
  tertiary = AmberPulse,
  onTertiary = ObsidianCanvas,
  tertiaryContainer = AmberPulseDim,
  onTertiaryContainer = AmberPulse,
  error = CrimsonCoral,
  onError = InkPrimary,
  errorContainer = CrimsonCoralDim,
  onErrorContainer = CrimsonCoral,
  background = ObsidianCanvas,
  onBackground = InkPrimary,
  surface = ObsidianSurface,
  onSurface = InkPrimary,
  surfaceVariant = ObsidianSurfaceVariant,
  onSurfaceVariant = InkSecondary,
  surfaceContainerLow = ObsidianSurface,
  surfaceContainer = ObsidianSurfaceVariant,
  surfaceContainerHigh = ObsidianSurfaceBright,
  outline = ObsidianOutline,
  outlineVariant = ObsidianOutlineSubtle,
)

val HomeLinkShapes = Shapes(
  extraSmall = RoundedCornerShape(6.dp),
  small = RoundedCornerShape(10.dp),
  medium = RoundedCornerShape(14.dp),
  large = RoundedCornerShape(20.dp),
  extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun HomeLinkTheme(content: @Composable () -> Unit) {
  MaterialTheme(
    colorScheme = HomeLinkDarkColorScheme,
    typography = HomeLinkTypography,
    shapes = HomeLinkShapes,
    content = content,
  )
}
