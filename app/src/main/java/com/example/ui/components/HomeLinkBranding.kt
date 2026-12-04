package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.AmberPulse
import com.example.ui.theme.AmberPulseDim
import com.example.ui.theme.ObsidianOutline
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceBright
import com.example.ui.theme.SignalCyan

@Composable
fun HomeLinkLogoMark(
  modifier: Modifier = Modifier,
  size: Dp = 36.dp,
  accentColor: Color = SignalCyan,
) {
  val logoDesc = stringResource(R.string.app_name)
  Box(
    modifier = modifier
      .size(size)
      .clip(RoundedCornerShape(10.dp))
      .background(ObsidianSurfaceBright)
      .border(1.dp, accentColor.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
      .semantics { contentDescription = logoDesc },
    contentAlignment = Alignment.Center,
  ) {
    Canvas(modifier = Modifier.size(size * 0.66f)) {
      val w = this.size.width
      val h = this.size.height

      // Geometric house roof
      val roofPath = Path().apply {
        moveTo(w * 0.10f, h * 0.46f)
        lineTo(w * 0.50f, h * 0.12f)
        lineTo(w * 0.90f, h * 0.46f)
      }
      drawPath(
        path = roofPath,
        color = accentColor,
        style = Stroke(width = w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round),
      )

      // Curved WireGuard tunnel arc inside the roof
      drawArc(
        color = accentColor,
        startAngle = 195f,
        sweepAngle = 150f,
        useCenter = false,
        topLeft = Offset(w * 0.22f, h * 0.42f),
        size = Size(w * 0.56f, h * 0.52f),
        style = Stroke(width = w * 0.09f, cap = StrokeCap.Round),
      )

      // Home gateway node endpoint
      drawCircle(
        color = accentColor,
        radius = w * 0.10f,
        center = Offset(w * 0.72f, h * 0.72f),
      )
    }
  }
}

@Composable
fun PreviewModeBadge(modifier: Modifier = Modifier) {
  Surface(
    modifier = modifier,
    shape = RoundedCornerShape(999.dp),
    color = AmberPulseDim.copy(alpha = 0.85f),
    border = BorderStroke(1.dp, AmberPulse.copy(alpha = 0.55f)),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(
        modifier = Modifier
          .size(6.dp)
          .clip(CircleShape)
          .background(AmberPulse),
      )
      Spacer(modifier = Modifier.width(6.dp))
      Text(
        text = stringResource(R.string.preview_badge_label),
        style = MaterialTheme.typography.labelSmall,
        color = AmberPulse,
      )
    }
  }
}

@Composable
fun TelemetryCard(
  modifier: Modifier = Modifier,
  borderColor: Color = ObsidianOutline,
  containerColor: Color = ObsidianSurface,
  content: @Composable ColumnScope.() -> Unit,
) {
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = MaterialTheme.shapes.medium,
    color = containerColor,
    border = BorderStroke(1.dp, borderColor),
    tonalElevation = 1.dp,
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
      content = content,
    )
  }
}

@Composable
fun StatusPill(
  text: String,
  dotColor: Color,
  backgroundColor: Color,
  modifier: Modifier = Modifier,
) {
  Surface(
    modifier = modifier,
    shape = RoundedCornerShape(999.dp),
    color = backgroundColor,
    border = BorderStroke(1.dp, dotColor.copy(alpha = 0.35f)),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(
        modifier = Modifier
          .size(7.dp)
          .clip(CircleShape)
          .background(dotColor),
      )
      Spacer(modifier = Modifier.width(6.dp))
      Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = dotColor,
      )
    }
  }
}
