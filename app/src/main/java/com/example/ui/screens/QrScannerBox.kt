package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.mlkit.vision.MlKitAnalyzer
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.ObsidianOutline
import com.example.ui.theme.SignalCyan
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode

@Composable
fun QrScannerBox(
  onQrScanned: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current

  var hasCameraPermission by remember {
    mutableStateOf(
      ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED,
    )
  }

  val cameraPermissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestPermission(),
  ) { granted ->
    hasCameraPermission = granted
  }

  if (!hasCameraPermission) {
    Column(
      modifier = modifier
        .fillMaxWidth()
        .height(240.dp)
        .clip(MaterialTheme.shapes.medium)
        .background(ObsidianCanvas)
        .border(1.dp, ObsidianOutline, MaterialTheme.shapes.medium)
        .padding(20.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center,
    ) {
      Icon(
        imageVector = Icons.Rounded.QrCodeScanner,
        contentDescription = stringResource(R.string.stage2_camera_perm_title),
        tint = SignalCyan,
        modifier = Modifier.size(36.dp),
      )
      Text(
        text = stringResource(R.string.stage2_camera_perm_title),
        style = MaterialTheme.typography.titleMedium,
        color = InkPrimary,
        modifier = Modifier.padding(top = 10.dp),
      )
      Text(
        text = stringResource(R.string.stage2_camera_perm_body),
        style = MaterialTheme.typography.bodyMedium,
        color = InkSecondary,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
      )
      Button(
        onClick = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("grant_camera_permission_button"),
        colors = ButtonDefaults.buttonColors(
          containerColor = SignalCyan,
          contentColor = ObsidianCanvas,
        ),
      ) {
        Text(
          text = stringResource(R.string.stage2_camera_grant_btn),
          fontWeight = FontWeight.SemiBold,
        )
      }
    }
    return
  }

  val infiniteTransition = rememberInfiniteTransition(label = "qrScanLive")
  val scanLineY by infiniteTransition.animateFloat(
    initialValue = 0.16f,
    targetValue = 0.84f,
    animationSpec = infiniteRepeatable(
      animation = tween(1800, easing = LinearEasing),
      repeatMode = RepeatMode.Reverse,
    ),
    label = "scanLineY",
  )

  val barcodeScanner = remember {
    val options = BarcodeScannerOptions.Builder()
      .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
      .build()
    BarcodeScanning.getClient(options)
  }

  val cameraController = remember(context) {
    LifecycleCameraController(context).apply {
      setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
    }
  }

  var hasEmitted by remember { mutableStateOf(false) }

  DisposableEffect(lifecycleOwner, cameraController, barcodeScanner) {
    val mainExecutor = ContextCompat.getMainExecutor(context)
    cameraController.setImageAnalysisAnalyzer(
      mainExecutor,
      MlKitAnalyzer(
        listOf(barcodeScanner),
        CameraController.COORDINATE_SYSTEM_VIEW_REFERENCED,
        mainExecutor,
      ) { result ->
        if (hasEmitted) return@MlKitAnalyzer
        val barcodes = result?.getValue(barcodeScanner)
        val raw = barcodes?.firstOrNull()?.rawValue
        if (!raw.isNullOrBlank()) {
          hasEmitted = true
          onQrScanned(raw)
        }
      },
    )
    runCatching {
      cameraController.bindToLifecycle(lifecycleOwner)
    }
    onDispose {
      runCatching { cameraController.clearImageAnalysisAnalyzer() }
      runCatching { cameraController.unbind() }
      runCatching { barcodeScanner.close() }
    }
  }

  Box(
    modifier = modifier
      .fillMaxWidth()
      .height(250.dp)
      .clip(MaterialTheme.shapes.medium)
      .background(ObsidianCanvas)
      .border(1.dp, ObsidianOutline, MaterialTheme.shapes.medium)
      .testTag("camera_qr_preview"),
  ) {
    AndroidView(
      modifier = Modifier.fillMaxSize(),
      factory = { ctx ->
        PreviewView(ctx).apply {
          implementationMode = PreviewView.ImplementationMode.COMPATIBLE
          controller = cameraController
        }
      },
    )

    Canvas(modifier = Modifier.fillMaxSize()) {
      val pad = 30.dp.toPx()
      val corner = 24.dp.toPx()
      val stroke = 3.dp.toPx()
      val w = size.width
      val h = size.height

      drawLine(SignalCyan, Offset(pad, pad), Offset(pad + corner, pad), stroke, StrokeCap.Round)
      drawLine(SignalCyan, Offset(pad, pad), Offset(pad, pad + corner), stroke, StrokeCap.Round)
      drawLine(SignalCyan, Offset(w - pad, pad), Offset(w - pad - corner, pad), stroke, StrokeCap.Round)
      drawLine(SignalCyan, Offset(w - pad, pad), Offset(w - pad, pad + corner), stroke, StrokeCap.Round)
      drawLine(SignalCyan, Offset(pad, h - pad), Offset(pad + corner, h - pad), stroke, StrokeCap.Round)
      drawLine(SignalCyan, Offset(pad, h - pad), Offset(pad, h - pad - corner), stroke, StrokeCap.Round)
      drawLine(SignalCyan, Offset(w - pad, h - pad), Offset(w - pad - corner, h - pad), stroke, StrokeCap.Round)
      drawLine(SignalCyan, Offset(w - pad, h - pad), Offset(w - pad, h - pad - corner), stroke, StrokeCap.Round)

      val y = h * scanLineY
      drawLine(
        color = SignalCyan.copy(alpha = 0.8f),
        start = Offset(pad + 8.dp.toPx(), y),
        end = Offset(w - pad - 8.dp.toPx(), y),
        strokeWidth = 2.dp.toPx(),
      )
    }
  }
}
