package com.xraypulse.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.xraypulse.app.R
import com.xraypulse.app.data.local.ServerProfileEntity
import com.xraypulse.app.data.local.SubscriptionEntity
import com.xraypulse.app.data.parser.ShareUriParser
import com.xraypulse.app.model.ButtonShapeParams
import com.xraypulse.app.model.ConnectButtonShape
import com.xraypulse.app.model.TransportType
import com.xraypulse.app.model.VpnProtocol
import com.xraypulse.app.model.VpnStatus
import com.xraypulse.app.ui.components.AppIcons
import com.xraypulse.app.ui.components.LocalAdaptiveLayout
import com.xraypulse.app.ui.components.PredictiveBackAlertDialog
import com.xraypulse.app.ui.components.formatBytes
import com.xraypulse.app.ui.components.formatDuration
import com.xraypulse.app.ui.components.formatExpireDate
import com.xraypulse.app.ui.components.latencyBadgeColor
import com.xraypulse.app.ui.components.toComposeShape
import com.xraypulse.app.ui.components.toDrawPath
import com.xraypulse.app.ui.components.tvFocusHighlight
import com.xraypulse.app.ui.viewmodel.ConnectUiState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs
import kotlin.math.roundToInt

// Extracted from ConnectScreen.kt: timer, import/rename dialogs and the
// connect button, so the main screen file stays manageable.

@Composable
internal fun ConnectionTimer(
    isConnected: Boolean,
    startedAtMillis: Long
) {
    val active = isConnected && startedAtMillis > 0L
    var elapsedMillis by remember { mutableLongStateOf(0L) }

    LaunchedEffect(active, startedAtMillis) {
        if (active) {
            while (isActive) {
                elapsedMillis = (System.currentTimeMillis() - startedAtMillis).coerceAtLeast(0L)
                delay(500L)
            }
        } else {
            elapsedMillis = 0L
        }
    }

    AnimatedVisibility(
        visible = active,
        enter = fadeIn(tween(340, easing = FastOutSlowInEasing)),
        exit = fadeOut(tween(240, easing = FastOutSlowInEasing))
    ) {
        Text(
            text = formatDuration(elapsedMillis),
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag("connection_timer_text")
        )
    }
}

@Composable
internal fun ManualLinkInputDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var link by remember { mutableStateOf("") }

    PredictiveBackAlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = DialogCornerShape,
        title = {
            Text(
                text = stringResource(R.string.menu_manual_input),
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.hint_manual_link_input),
                            style = MaterialTheme.typography.bodySmall
                        )
                    },
                    maxLines = 4,
                    shape = DialogInputShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manual_link_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(link) },
                enabled = link.isNotBlank(),
                modifier = Modifier.testTag("manual_link_confirm_button")
            ) {
                Text(stringResource(R.string.action_add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
internal fun ImportLinkConfirmDialog(
    payload: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    // Show the parsed server (name, protocol, endpoint) or the subscription
    // URL so the user sees exactly what is about to be added.
    val preview = remember(payload) { describeImportPayload(payload) }
    PredictiveBackAlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = DialogCornerShape,
        title = {
            Text(
                text = stringResource(R.string.dialog_import_link_title),
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            val previewText = if (preview.serverCount > 1) {
                val shown = preview.serverLines.take(5).joinToString("\n")
                val extra = preview.serverCount - 5
                stringResource(R.string.dialog_import_multiple_desc, preview.serverCount) +
                    "\n" + shown +
                    (if (extra > 0) "\n+" + extra + "…" else "")
            } else {
                preview.single
            }
            Text(
                text = previewText,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("import_link_preview")
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier.testTag("import_link_confirm_button")
            ) {
                Text(stringResource(R.string.action_add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

internal data class ImportPreview(
    val single: String,
    val serverCount: Int = 0,
    val serverLines: List<String> = emptyList()
)

internal fun describeImportPayload(raw: String): ImportPreview {
    val trimmed = raw.trim()
    val firstLine = trimmed.lineSequence().firstOrNull().orEmpty().trim()
    // Bulk-импорт: диалог обязан показывать, сколько серверов будет добавлено
    // и какие именно, а не только первый из списка.
    val parsedServers = ShareUriParser.parseBulk(trimmed)
    if (parsedServers.size > 1) {
        return ImportPreview(
            single = parsedServers.size.toString(),
            serverCount = parsedServers.size,
            serverLines = parsedServers.map { p ->
                "• ${p.name} (${p.protocol.displayName} ${p.address}:${p.port})"
            }
        )
    }
    val parsed = ShareUriParser.parseSingle(firstLine)
    if (parsed != null) {
        val endpoint = "${parsed.address}:${parsed.port}"
        return ImportPreview("${parsed.name} (${parsed.protocol.displayName} $endpoint)")
    }
    if (firstLine.startsWith("https://", ignoreCase = true) ||
        firstLine.startsWith("http://", ignoreCase = true)
    ) {
        return ImportPreview(firstLine)
    }
    return ImportPreview(firstLine.ifBlank { raw.take(200) })
}

@Composable
internal fun RenameSubscriptionDialog(
    currentName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember(currentName) { mutableStateOf(currentName) }

    PredictiveBackAlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = DialogCornerShape,
        title = {
            Text(
                text = stringResource(R.string.dialog_rename_sub_title),
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                placeholder = {
                    Text(
                        text = stringResource(R.string.hint_sub_name),
                        style = MaterialTheme.typography.bodySmall
                    )
                },
                shape = DialogInputShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("rename_subscription_input")
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name) },
                enabled = name.isNotBlank(),
                modifier = Modifier.testTag("rename_subscription_confirm")
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
internal fun ConnectSquareButton(
    status: VpnStatus,
    buttonShape: ConnectButtonShape,
    buttonShapeParams: ButtonShapeParams,
    connectingSpeedDegPerSec: Int,
    connectedSpeedDegPerSec: Int,
    outerBoxSize: Dp,
    squareSize: Dp,
    cornerRadius: Dp,
    borderWidth: Dp,
    iconSize: Dp,
    spinnerSize: Dp,
    spinnerStrokeWidth: Dp,
    testTagName: String,
    elevated: Boolean = false,
    buttonModifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val isConnected = status == VpnStatus.CONNECTED
    val isConnecting = status == VpnStatus.CONNECTING || status == VpnStatus.DISCONNECTING

    // Store angle in State without `by` delegate so ONLY graphicsLayer reads it (zero Composition recompositions)
    val angleState = remember { mutableFloatStateOf(0f) }

    LaunchedEffect(status, buttonShape, connectingSpeedDegPerSec, connectedSpeedDegPerSec) {
        if (buttonShape == ConnectButtonShape.CIRCLE) {
            angleState.floatValue = 0f
            return@LaunchedEffect
        }
        when (status) {
            VpnStatus.CONNECTING, VpnStatus.DISCONNECTING -> {
                val speed = connectingSpeedDegPerSec.coerceIn(0, 360).toFloat()
                if (speed > 0f) {
                    var lastNanos = 0L
                    while (isActive) {
                        val frameNanos = withFrameNanos { it }
                        if (lastNanos != 0L) {
                            val deltaSec = (frameNanos - lastNanos) / 1_000_000_000f
                            angleState.floatValue = (angleState.floatValue + speed * deltaSec) % 360f
                        }
                        lastNanos = frameNanos
                    }
                }
            }

            VpnStatus.CONNECTED -> {
                val speed = connectedSpeedDegPerSec.coerceIn(0, 360).toFloat()
                if (speed > 0f) {
                    var lastNanos = 0L
                    while (isActive) {
                        val frameNanos = withFrameNanos { it }
                        if (lastNanos != 0L) {
                            val deltaSec = (frameNanos - lastNanos) / 1_000_000_000f
                            angleState.floatValue = (angleState.floatValue + speed * deltaSec) % 360f
                        }
                        lastNanos = frameNanos
                    }
                }
            }

            VpnStatus.DISCONNECTED, VpnStatus.ERROR -> {
                val cur = angleState.floatValue
                if (cur != 0f) {
                    val symmetryStep = when (buttonShape) {
                        ConnectButtonShape.SQUARE,
                        ConnectButtonShape.ROUNDED_SQUARE,
                        ConnectButtonShape.SQUIRCLE,
                        ConnectButtonShape.COOKIE_4 -> 90f
                        ConnectButtonShape.COOKIE_6 -> 60f
                        ConnectButtonShape.COOKIE_9 -> 40f
                        ConnectButtonShape.PILL,
                        ConnectButtonShape.OVAL -> 180f
                        ConnectButtonShape.ARCH -> 360f
                        ConnectButtonShape.CIRCLE -> 90f
                    }
                    val target = (cur / symmetryStep).roundToInt() * symmetryStep
                    animate(
                        initialValue = cur,
                        targetValue = target,
                        animationSpec = tween(durationMillis = 480, easing = FastOutSlowInEasing)
                    ) { value, _ ->
                        angleState.floatValue = value
                    }
                    angleState.floatValue = 0f
                }
            }
        }
    }

    var prevStatus by remember { mutableStateOf(status) }
    var activeTargetStatus by remember { mutableStateOf(status) }
    val statusTransition = remember { Animatable(1f) }
    LaunchedEffect(status) {
        if (activeTargetStatus != status) {
            prevStatus = activeTargetStatus
            activeTargetStatus = status
            statusTransition.snapTo(0f)
            statusTransition.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing)
            )
            prevStatus = status
        }
    }

    val colorScheme = MaterialTheme.colorScheme
    val transitionT = statusTransition.value
    val buttonColor = lerp(
        connectButtonBgFor(prevStatus, colorScheme),
        connectButtonBgFor(activeTargetStatus, colorScheme),
        transitionT
    )
    val iconTint = lerp(
        connectButtonIconTintFor(prevStatus, colorScheme),
        connectButtonIconTintFor(activeTargetStatus, colorScheme),
        transitionT
    )
    val borderColor = lerp(
        connectButtonBorderFor(prevStatus, colorScheme),
        connectButtonBorderFor(activeTargetStatus, colorScheme),
        transitionT
    )

    val resolvedShape = remember(buttonShape, buttonShapeParams) {
        buttonShape.toComposeShape(buttonShapeParams)
    }

    Box(
        modifier = Modifier.size(outerBoxSize),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = buttonModifier
                .size(squareSize)
                .tvFocusHighlight(cornerRadius = cornerRadius, scaleOnFocus = 1.05f, strokeWidth = 3.dp)
                // Outer layer only rotates: no clip and no shadow along the
                // complex contour, so the stroke is never cut off at the edges.
                .graphicsLayer { rotationZ = angleState.floatValue }
                // Inner layer composites offscreen while the shape path is
                // filled and stroked; the path is built once per size.
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithCache {
                    val path = resolvedShape.toDrawPath(size, layoutDirection, this)
                    val strokeWidthPx = borderWidth.toPx() * 2f
                    onDrawBehind {
                        drawPath(path, color = buttonColor)
                        drawPath(path, color = borderColor, style = Stroke(width = strokeWidthPx))
                    }
                }
                .clip(resolvedShape)
                .clickable(onClick = onClick)
                .testTag(testTagName)
        )

        AnimatedContent(
            targetState = isConnecting,
            transitionSpec = {
                (fadeIn(tween(260, easing = FastOutSlowInEasing)) +
                    scaleIn(initialScale = 0.82f, animationSpec = tween(260, easing = FastOutSlowInEasing)))
                    .togetherWith(
                        fadeOut(tween(180, easing = FastOutSlowInEasing)) +
                            scaleOut(targetScale = 0.82f, animationSpec = tween(180, easing = FastOutSlowInEasing))
                    )
            },
            label = "button_center_icon"
        ) { loading ->
            if (loading) {
                CircularProgressIndicator(
                    color = iconTint,
                    strokeWidth = spinnerStrokeWidth,
                    modifier = Modifier.size(spinnerSize)
                )
            } else {
                Icon(
                    imageVector = AppIcons.PowerSettingsNew,
                    contentDescription = if (isConnected) {
                        stringResource(R.string.action_disconnect)
                    } else {
                        stringResource(R.string.action_connect)
                    },
                    tint = iconTint,
                    modifier = Modifier.size(iconSize)
                )
            }
        }
    }
}

internal fun connectButtonBgFor(status: VpnStatus, cs: ColorScheme): Color = when (status) {
    VpnStatus.DISCONNECTED -> cs.surfaceContainerHighest
    VpnStatus.CONNECTING, VpnStatus.DISCONNECTING -> cs.primary.copy(alpha = 0.78f)
    VpnStatus.CONNECTED -> cs.primary
    VpnStatus.ERROR -> cs.error
}

internal fun connectButtonIconTintFor(status: VpnStatus, cs: ColorScheme): Color = when (status) {
    VpnStatus.DISCONNECTED -> cs.onSurface
    VpnStatus.CONNECTING, VpnStatus.DISCONNECTING, VpnStatus.CONNECTED -> cs.onPrimary
    VpnStatus.ERROR -> cs.onError
}

internal fun connectButtonBorderFor(status: VpnStatus, cs: ColorScheme): Color = when (status) {
    VpnStatus.DISCONNECTED -> cs.outline.copy(alpha = 0.45f)
    VpnStatus.CONNECTING, VpnStatus.DISCONNECTING -> cs.primary.copy(alpha = 0.6f)
    VpnStatus.CONNECTED -> cs.primaryContainer
    VpnStatus.ERROR -> cs.errorContainer
}
