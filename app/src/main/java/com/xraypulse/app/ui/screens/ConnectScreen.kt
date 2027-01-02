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
import androidx.compose.foundation.layout.width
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

private val HeaderButtonShape = RoundedCornerShape(14.dp)
private val MenuCornerShape = RoundedCornerShape(16.dp)
private val SubscriptionCardShape = RoundedCornerShape(28.dp)
private val ActionTileShape = RoundedCornerShape(12.dp)
private val ServerRowShape = RoundedCornerShape(16.dp)
private val ProgressTrackShape = RoundedCornerShape(6.dp)
internal val DialogCornerShape = RoundedCornerShape(24.dp)
internal val DialogInputShape = RoundedCornerShape(14.dp)
private val StatusPillShape = RoundedCornerShape(18.dp)

@Composable
private fun rememberSmoothFlingBehavior(frictionMultiplier: Float = 0.68f): FlingBehavior {
    // Finish the fling once the velocity decays below ~30 dp/s: a tiny
    // threshold leaves a long invisible tail during which the main list keeps
    // scrolling (and keeps taking touch) after it visually stopped.
    val absVelocityThresholdPx = with(LocalDensity.current) { 30.dp.toPx() }
    val decaySpec = remember(frictionMultiplier, absVelocityThresholdPx) {
        exponentialDecay<Float>(
            frictionMultiplier = frictionMultiplier,
            absVelocityThreshold = absVelocityThresholdPx
        )
    }
    return remember(decaySpec) {
        object : FlingBehavior {
            override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
                if (abs(initialVelocity) <= 1f) return initialVelocity
                var velocityLeft = initialVelocity
                var lastValue = 0f
                AnimationState(
                    initialValue = 0f,
                    initialVelocity = initialVelocity
                ).animateDecay(decaySpec) {
                    val delta = value - lastValue
                    val consumed = scrollBy(delta)
                    lastValue = value
                    velocityLeft = this.velocity
                    if (abs(delta - consumed) > 0.5f) {
                        cancelAnimation()
                    }
                }
                return velocityLeft
            }
        }
    }
}

@Composable
fun ConnectScreen(
    uiState: ConnectUiState,
    sessionTrafficBytesFlow: StateFlow<Long>,
    onToggleConnection: () -> Unit,
    onSelectProfile: (Long) -> Unit,
    onReorderProfiles: (List<Long>) -> Unit = {},
    onReorderSubscriptions: (List<Long>) -> Unit = {},
    onRefreshSubscription: (Long?) -> Unit,
    onRenameSubscription: (Long, String) -> Unit,
    onDeleteProfiles: (List<ServerProfileEntity>) -> Unit = {},
    onDeleteSubscription: (Long) -> Unit,
    onPingProfile: (ServerProfileEntity) -> Unit,
    onPingSubscription: (Long?) -> Unit,
    onImportClipboard: () -> Unit,
    onImportManualLink: (String) -> Unit,
    pendingImportText: String? = null,
    onConsumePendingImport: () -> Unit = {},
    onOpenSettings: () -> Unit,
    onShareProfile: (ServerProfileEntity) -> Unit = {},
    onShareSubscription: (SubscriptionEntity) -> Unit = {},
    onShareServers: (List<ServerProfileEntity>) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val adaptive = LocalAdaptiveLayout.current
    val haptic = LocalHapticFeedback.current
    val session = uiState.session
    val selectedProfile = uiState.selectedProfile
    var addMenuExpanded by remember { mutableStateOf(false) }
    var showManualLinkDialog by remember { mutableStateOf(false) }
    var renamingSubscription by remember { mutableStateOf<SubscriptionEntity?>(null) }
    var profilesToDelete by remember { mutableStateOf<List<ServerProfileEntity>>(emptyList()) }
    var isDraggingServer by remember { mutableStateOf(false) }
    val expandedCardIds = remember { mutableStateMapOf<Long, Boolean>() }

    val scope = rememberCoroutineScope()
    val subDensity = LocalDensity.current
    val subSpacingPx = remember(subDensity) { with(subDensity) { 16.dp.toPx() } }
    val subDefaultHeightPx = remember(subDensity) { with(subDensity) { 120.dp.toPx() } }
    val subBoundaryOvershootPx = remember(subDensity) { with(subDensity) { 24.dp.toPx() } }
    val subPointerRootY = remember { mutableFloatStateOf(0f) }
    val mainListTopPx = remember { mutableFloatStateOf(0f) }
    val mainListHeightPx = remember { mutableFloatStateOf(0f) }
    val currentOnReorderSubscriptions by rememberUpdatedState(onReorderSubscriptions)

    // Перетасывание карточек подписок в главном списке: та же модель, что у
    // серверов внутри карточки — порядок в композиции не меняется до отпускания.
    val subDragState = remember {
        DragReorderState<SubscriptionEntity>(
            scope = scope,
            spacingPx = subSpacingPx,
            defaultRowHeightPx = subDefaultHeightPx,
            boundaryOvershootPx = subBoundaryOvershootPx,
            idOf = { it.id }
        )
    }
    LaunchedEffect(uiState.subscriptions) {
        subDragState.onSourceItemsChanged(uiState.subscriptions)
    }
    val displaySubscriptions = subDragState.order

    val heroFocusRequester = remember { FocusRequester() }
    LaunchedEffect(adaptive.isTv) {
        if (adaptive.isTv) {
            runCatching { heroFocusRequester.requestFocus() }
        }
    }

    val listState = rememberLazyListState()
    // Set while a gesture that started on a scrollable inner server list has
    // stopped a main-list fling and taken over the gesture (see the pointer
    // input on the inner list container in SubscriptionCardWindow).
    val mainListScrollSuppressed = remember { mutableStateOf(false) }

    // Автопрокрутка главного списка у краёв, пока таскается карточка подписки.
    LaunchedEffect(subDragState.draggedId) {
        if (subDragState.draggedId == null) return@LaunchedEffect
        val autoScrollEdgePx = with(subDensity) { 48.dp.toPx() }
        val autoScrollSpeedPx = with(subDensity) { 300.dp.toPx() }
        var lastFrame = withFrameNanos { it }
        while (true) {
            val frame = withFrameNanos { it }
            val dt = (frame - lastFrame) / 1_000_000_000f
            lastFrame = frame
            val pointerY = subPointerRootY.floatValue
            val windowTop = mainListTopPx.floatValue
            val windowBottom = windowTop + mainListHeightPx.floatValue
            val speed = when {
                pointerY - windowTop < autoScrollEdgePx ->
                    -autoScrollSpeedPx * (1f - ((pointerY - windowTop) / autoScrollEdgePx).coerceIn(0f, 1f))
                windowBottom - pointerY < autoScrollEdgePx ->
                    autoScrollSpeedPx * (1f - ((windowBottom - pointerY) / autoScrollEdgePx).coerceIn(0f, 1f))
                else -> 0f
            }
            if (speed != 0f && dt > 0f) {
                val consumed = listState.dispatchRawDelta(speed * dt)
                if (consumed != 0f) subDragState.onScrolled(consumed)
            }
        }
    }

    val smoothFlingBehavior = rememberSmoothFlingBehavior()
    val density = LocalDensity.current
    val squareBottomFromItemTopPx = remember(density) { with(density) { 198.dp.toPx() } }
    val squareHeightPx = remember(density) { with(density) { 148.dp.toPx() } }

    val profilesBySubscription = remember(uiState.profiles) {
        uiState.profiles.groupBy { it.subscriptionId }
    }
    val localProfiles = remember(profilesBySubscription) {
        profilesBySubscription[null].orEmpty()
    }

    val showMiniConnectButton by remember(squareBottomFromItemTopPx, squareHeightPx) {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val heroInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.key == "hero_section" }
            if (heroInfo == null) {
                listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
            } else {
                val visibleSquareBottomPx = heroInfo.offset - layoutInfo.viewportStartOffset + squareBottomFromItemTopPx
                visibleSquareBottomPx <= squareHeightPx * 0.5f
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(
                horizontal = adaptive.screenHorizontalPadding,
                vertical = adaptive.screenVerticalPadding
            )
    ) {
        // Pinned top header: App brand + xray version on the left; "+" and Settings buttons side-by-side on the right
        Row(
            modifier = Modifier
                .widthIn(max = 1120.dp)
                .fillMaxWidth()
                .align(Alignment.CenterHorizontally)
                .padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = session.xrayVersion,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("xray_version_label")
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box {
                    val addInteractionSource = remember { MutableInteractionSource() }
                    val isAddPressed by addInteractionSource.collectIsPressedAsState()
                    val plusHighlight by animateFloatAsState(
                        targetValue = if (isAddPressed || addMenuExpanded) 1f else 0f,
                        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                        label = "add_plus_highlight"
                    )
                    val plusColor = lerp(
                        MaterialTheme.colorScheme.onSurface,
                        MaterialTheme.colorScheme.primary,
                        plusHighlight
                    )

                    Surface(
                        shape = HeaderButtonShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier
                            .size(48.dp)
                            .tvFocusHighlight(cornerRadius = 14.dp, scaleOnFocus = 1.06f)
                            .clip(HeaderButtonShape)
                            .clickable(
                                interactionSource = addInteractionSource,
                                indication = ripple(),
                                onClick = { addMenuExpanded = true }
                            )
                            .testTag("top_add_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Canvas(modifier = Modifier.size(20.dp)) {
                                val stroke = 3.2.dp.toPx()
                                val cx = size.width / 2f
                                val cy = size.height / 2f
                                val c = plusColor
                                drawLine(
                                    color = c,
                                    start = Offset(cx, stroke / 2f),
                                    end = Offset(cx, size.height - stroke / 2f),
                                    strokeWidth = stroke,
                                    cap = StrokeCap.Round
                                )
                                drawLine(
                                    color = c,
                                    start = Offset(stroke / 2f, cy),
                                    end = Offset(size.width - stroke / 2f, cy),
                                    strokeWidth = stroke,
                                    cap = StrokeCap.Round
                                )
                            }
                        }
                    }

                    DropdownMenu(
                        expanded = addMenuExpanded,
                        onDismissRequest = { addMenuExpanded = false },
                        shape = MenuCornerShape,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = stringResource(R.string.menu_import_clipboard),
                                    style = MaterialTheme.typography.bodyLarge
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = AppIcons.ContentPaste,
                                    contentDescription = stringResource(R.string.menu_import_clipboard)
                                )
                            },
                            onClick = {
                                addMenuExpanded = false
                                onImportClipboard()
                            },
                            modifier = Modifier.testTag("menu_item_clipboard")
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = stringResource(R.string.menu_manual_input),
                                    style = MaterialTheme.typography.bodyLarge
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Edit,
                                    contentDescription = stringResource(R.string.menu_manual_input)
                                )
                            },
                            onClick = {
                                addMenuExpanded = false
                                showManualLinkDialog = true
                            },
                            modifier = Modifier.testTag("menu_item_manual")
                        )
                    }
                }

                val settingsInteractionSource = remember { MutableInteractionSource() }
                val isSettingsPressed by settingsInteractionSource.collectIsPressedAsState()
                val settingsHighlight by animateFloatAsState(
                    targetValue = if (isSettingsPressed) 1f else 0f,
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                    label = "settings_gear_highlight"
                )
                val settingsTint = lerp(
                    MaterialTheme.colorScheme.onSurface,
                    MaterialTheme.colorScheme.primary,
                    settingsHighlight
                )

                Surface(
                    shape = HeaderButtonShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier
                        .size(48.dp)
                        .tvFocusHighlight(cornerRadius = 14.dp, scaleOnFocus = 1.06f)
                        .clip(HeaderButtonShape)
                        .clickable(
                            interactionSource = settingsInteractionSource,
                            indication = ripple(),
                            onClick = onOpenSettings
                        )
                        .testTag("top_settings_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = stringResource(R.string.settings_title),
                            tint = settingsTint,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }
        }

        // Responsive body: Two-pane side-by-side on Tablets/TV/Landscape, vertical scrolling column on Phones
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            val useTwoPane = adaptive.useTwoPaneConnect || maxWidth >= 680.dp

            if (useTwoPane) {
                val compactHeight = maxHeight < 420.dp
                val heroOuterSize = if (compactHeight) 144.dp else 212.dp
                val heroSquareSize = if (compactHeight) 114.dp else 160.dp
                val heroIconSize = if (compactHeight) 38.dp else 54.dp

                Row(
                    modifier = Modifier
                        .widthIn(max = 1120.dp)
                        .fillMaxSize()
                        .align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Left Pinned Hero Pane
                    Column(
                        modifier = Modifier
                            .weight(0.42f)
                            .fillMaxHeight()
                            .padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
                    ) {
                        ConnectSquareButton(
                            status = session.status,
                            buttonShape = uiState.settings.connectButtonShape,
                            buttonShapeParams = uiState.settings.buttonShapeParams,
                            connectingSpeedDegPerSec = uiState.settings.connectingRotationSpeed,
                            connectedSpeedDegPerSec = uiState.settings.connectedRotationSpeed,
                            outerBoxSize = heroOuterSize,
                            squareSize = heroSquareSize,
                            cornerRadius = 36.dp,
                            borderWidth = 2.dp,
                            iconSize = heroIconSize,
                            spinnerSize = heroIconSize * 0.92f,
                            spinnerStrokeWidth = 3.dp,
                            testTagName = "connect_toggle_button",
                            buttonModifier = Modifier.focusRequester(heroFocusRequester),
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onToggleConnection()
                            }
                        )

                        Box(
                            modifier = Modifier.height(26.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            ConnectionTimer(
                                isConnected = session.status == VpnStatus.CONNECTED,
                                startedAtMillis = session.startedAtMillis
                            )
                        }

                        if (!compactHeight) {
                            val statusText = when (session.status) {
                                VpnStatus.DISCONNECTED -> stringResource(R.string.status_disconnected)
                                VpnStatus.CONNECTING -> stringResource(R.string.status_connecting)
                                VpnStatus.CONNECTED -> stringResource(R.string.status_connected)
                                VpnStatus.DISCONNECTING -> stringResource(R.string.status_disconnecting)
                                VpnStatus.ERROR -> stringResource(R.string.status_error)
                            }
                            Surface(
                                shape = StatusPillShape,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(
                                    1.dp,
                                    MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                                ),
                                modifier = Modifier.widthIn(max = 320.dp)
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = statusText,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (session.status == VpnStatus.ERROR) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.primary
                                        }
                                    )
                                    Text(
                                        text = selectedProfile?.name ?: stringResource(R.string.label_no_server_selected),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    // Right Scrollable Subscriptions & Server List Pane
                    LazyColumn(
                        state = listState,
                        flingBehavior = smoothFlingBehavior,
                        userScrollEnabled = !isDraggingServer && !subDragState.isDragging && !mainListScrollSuppressed.value,
                        modifier = Modifier
                            .weight(0.58f)
                            .fillMaxHeight()
                            .onGloballyPositioned {
                                mainListTopPx.floatValue = it.positionInRoot().y
                                mainListHeightPx.floatValue = it.size.height.toFloat()
                            },
                        contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        items(
                            items = displaySubscriptions,
                            key = { "sub_${it.id}" },
                            contentType = { "subscription_card" }
                        ) { sub ->
                            val subProfiles = profilesBySubscription[sub.id].orEmpty()
                            val isExpanded = expandedCardIds[sub.id] ?: false
                            SubscriptionCardWindow(
                                subscription = sub,
                                profiles = subProfiles,
                                selectedProfile = selectedProfile,
                                testingProfileIds = uiState.testingProfileIds,
                                sessionTrafficBytesFlow = sessionTrafficBytesFlow,
                                isSyncing = uiState.isSyncing || sub.id in uiState.syncingSubscriptionIds,
                                isListExpanded = isExpanded,
                                marqueeEnabled = uiState.settings.marqueeEnabled,
                                onRefresh = { onRefreshSubscription(sub.id) },
                                onRename = { renamingSubscription = sub },
                                onDelete = { onDeleteSubscription(sub.id) },
                            onDeleteProfiles = { profilesToDelete = it },
                                onToggleList = { expandedCardIds[sub.id] = !isExpanded },
                                onSelectProfile = onSelectProfile,
                                onReorderProfiles = onReorderProfiles,
                                onDraggingChange = { isDraggingServer = it },
                                onPingProfile = onPingProfile,
                                onPingAll = { onPingSubscription(sub.id) },
                                onShareProfile = onShareProfile,
                                onShareSubscription = { onShareSubscription(sub) },
                                onShareServers = { onShareServers(subProfiles) },
                                subscriptionDragState = subDragState,
                                subscriptionPointerRootY = subPointerRootY,
                                onSubscriptionDragFinished = { newOrderIds ->
                                    val oldOrderIds = uiState.subscriptions.map { it.id }
                                    if (newOrderIds != null && newOrderIds.size > 1 &&
                                        newOrderIds != oldOrderIds
                                    ) {
                                        currentOnReorderSubscriptions(newOrderIds)
                                    }
                                },
                                mainListState = listState,
                                mainScrollSuppressed = mainListScrollSuppressed,
                                modifier = Modifier.animateItem(
                                    fadeInSpec = tween(220, easing = FastOutSlowInEasing),
                                    placementSpec = null,
                                    fadeOutSpec = tween(180, easing = FastOutSlowInEasing)
                                )
                            )
                        }

                        if (localProfiles.isNotEmpty() || uiState.subscriptions.isEmpty()) {
                            item(key = "local_profiles_card", contentType = "local_card") {
                                val isExpanded = expandedCardIds[-1L] ?: false
                                SubscriptionCardWindow(
                                    subscription = null,
                                    profiles = localProfiles,
                                    selectedProfile = selectedProfile,
                                    testingProfileIds = uiState.testingProfileIds,
                                    sessionTrafficBytesFlow = sessionTrafficBytesFlow,
                                    isSyncing = uiState.isSyncing,
                                    isListExpanded = isExpanded,
                                    marqueeEnabled = uiState.settings.marqueeEnabled,
                                    onRefresh = { onRefreshSubscription(null) },
                                    onRename = {},
                                    onDelete = {},
                                onDeleteProfiles = { profilesToDelete = it },
                                    onToggleList = { expandedCardIds[-1L] = !isExpanded },
                                    onSelectProfile = onSelectProfile,
                                    onReorderProfiles = onReorderProfiles,
                                    onDraggingChange = { isDraggingServer = it },
                                    onPingProfile = onPingProfile,
                                    onPingAll = { onPingSubscription(null) },
                                    onShareProfile = onShareProfile,
                                    onShareSubscription = {},
                                    onShareServers = { onShareServers(localProfiles) },
                                    subscriptionDragState = subDragState,
                                    subscriptionPointerRootY = subPointerRootY,
                                    onSubscriptionDragFinished = { newOrderIds ->
                                        val oldOrderIds = uiState.subscriptions.map { it.id }
                                        if (newOrderIds != null && newOrderIds.size > 1 &&
                                            newOrderIds != oldOrderIds
                                        ) {
                                            currentOnReorderSubscriptions(newOrderIds)
                                        }
                                    },
                                    mainListState = listState,
                                    mainScrollSuppressed = mainListScrollSuppressed,
                                    modifier = Modifier.animateItem(
                                        fadeInSpec = tween(220, easing = FastOutSlowInEasing),
                                        placementSpec = null,
                                        fadeOutSpec = tween(180, easing = FastOutSlowInEasing)
                                    )
                                )
                            }
                        }
                    }
                }
            } else {
                // Single-pane vertical scrolling layout for Smartphones
                LazyColumn(
                    state = listState,
                    flingBehavior = smoothFlingBehavior,
                    userScrollEnabled = !isDraggingServer && !subDragState.isDragging && !mainListScrollSuppressed.value,
                    modifier = Modifier
                        .widthIn(max = 640.dp)
                        .fillMaxSize()
                        .align(Alignment.TopCenter)
                        .onGloballyPositioned {
                            mainListTopPx.floatValue = it.positionInRoot().y
                            mainListHeightPx.floatValue = it.size.height.toFloat()
                        },
                    contentPadding = PaddingValues(top = 12.dp, bottom = 92.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    item(key = "hero_section", contentType = "hero") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 24.dp, bottom = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ConnectSquareButton(
                                status = session.status,
                                buttonShape = uiState.settings.connectButtonShape,
                                buttonShapeParams = uiState.settings.buttonShapeParams,
                                connectingSpeedDegPerSec = uiState.settings.connectingRotationSpeed,
                                connectedSpeedDegPerSec = uiState.settings.connectedRotationSpeed,
                                outerBoxSize = 200.dp,
                                squareSize = 148.dp,
                                cornerRadius = 34.dp,
                                borderWidth = 2.dp,
                                iconSize = 50.dp,
                                spinnerSize = 46.dp,
                                spinnerStrokeWidth = 3.dp,
                                testTagName = "connect_toggle_button",
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onToggleConnection()
                                }
                            )

                            Box(
                                modifier = Modifier.height(26.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                ConnectionTimer(
                                    isConnected = session.status == VpnStatus.CONNECTED,
                                    startedAtMillis = session.startedAtMillis
                                )
                            }
                        }
                    }

                    items(
                        items = displaySubscriptions,
                        key = { "sub_${it.id}" },
                        contentType = { "subscription_card" }
                    ) { sub ->
                        val subProfiles = profilesBySubscription[sub.id].orEmpty()
                        val isExpanded = expandedCardIds[sub.id] ?: false
                        SubscriptionCardWindow(
                            subscription = sub,
                            profiles = subProfiles,
                            selectedProfile = selectedProfile,
                            testingProfileIds = uiState.testingProfileIds,
                            sessionTrafficBytesFlow = sessionTrafficBytesFlow,
                            isSyncing = uiState.isSyncing || sub.id in uiState.syncingSubscriptionIds,
                            isListExpanded = isExpanded,
                            marqueeEnabled = uiState.settings.marqueeEnabled,
                            onRefresh = { onRefreshSubscription(sub.id) },
                            onRename = { renamingSubscription = sub },
                            onDelete = { onDeleteSubscription(sub.id) },
                            onDeleteProfiles = { profilesToDelete = it },
                            onToggleList = { expandedCardIds[sub.id] = !isExpanded },
                            onSelectProfile = onSelectProfile,
                            onReorderProfiles = onReorderProfiles,
                            onDraggingChange = { isDraggingServer = it },
                            onPingProfile = onPingProfile,
                            onPingAll = { onPingSubscription(sub.id) },
                            onShareProfile = onShareProfile,
                            onShareSubscription = { onShareSubscription(sub) },
                            onShareServers = { onShareServers(subProfiles) },
                            subscriptionDragState = subDragState,
                            subscriptionPointerRootY = subPointerRootY,
                            onSubscriptionDragFinished = { newOrderIds ->
                                val oldOrderIds = uiState.subscriptions.map { it.id }
                                if (newOrderIds != null && newOrderIds.size > 1 &&
                                    newOrderIds != oldOrderIds
                                ) {
                                    currentOnReorderSubscriptions(newOrderIds)
                                }
                            },
                            mainListState = listState,
                            mainScrollSuppressed = mainListScrollSuppressed,
                            modifier = Modifier.animateItem(
                                fadeInSpec = tween(220, easing = FastOutSlowInEasing),
                                placementSpec = null,
                                fadeOutSpec = tween(180, easing = FastOutSlowInEasing)
                            )
                        )
                    }

                    if (localProfiles.isNotEmpty() || uiState.subscriptions.isEmpty()) {
                        item(key = "local_profiles_card", contentType = "local_card") {
                            val isExpanded = expandedCardIds[-1L] ?: false
                            SubscriptionCardWindow(
                                subscription = null,
                                profiles = localProfiles,
                                selectedProfile = selectedProfile,
                                testingProfileIds = uiState.testingProfileIds,
                                sessionTrafficBytesFlow = sessionTrafficBytesFlow,
                                isSyncing = uiState.isSyncing,
                                isListExpanded = isExpanded,
                                marqueeEnabled = uiState.settings.marqueeEnabled,
                                onRefresh = { onRefreshSubscription(null) },
                                onRename = {},
                                onDelete = {},
                                onDeleteProfiles = { profilesToDelete = it },
                                onToggleList = { expandedCardIds[-1L] = !isExpanded },
                                onSelectProfile = onSelectProfile,
                                onReorderProfiles = onReorderProfiles,
                                onDraggingChange = { isDraggingServer = it },
                                onPingProfile = onPingProfile,
                                onPingAll = { onPingSubscription(null) },
                                onShareProfile = onShareProfile,
                                onShareSubscription = {},
                                onShareServers = { onShareServers(localProfiles) },
                                subscriptionDragState = subDragState,
                                subscriptionPointerRootY = subPointerRootY,
                                onSubscriptionDragFinished = { newOrderIds ->
                                    val oldOrderIds = uiState.subscriptions.map { it.id }
                                    if (newOrderIds != null && newOrderIds.size > 1 &&
                                        newOrderIds != oldOrderIds
                                    ) {
                                        currentOnReorderSubscriptions(newOrderIds)
                                    }
                                },
                                mainListState = listState,
                                mainScrollSuppressed = mainListScrollSuppressed,
                                modifier = Modifier.animateItem(
                                    fadeInSpec = tween(220, easing = FastOutSlowInEasing),
                                    placementSpec = null,
                                    fadeOutSpec = tween(180, easing = FastOutSlowInEasing)
                                )
                            )
                        }
                    }
                }

                // Bottom-left mini copy of the connect button when the hero button is scrolled off-screen
                androidx.compose.animation.AnimatedVisibility(
                    visible = showMiniConnectButton,
                    enter = fadeIn(tween(300, easing = FastOutSlowInEasing)) +
                        scaleIn(
                            initialScale = 0.72f,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow
                            )
                        ),
                    exit = fadeOut(tween(240, easing = FastOutSlowInEasing)) +
                        scaleOut(
                            targetScale = 0.72f,
                            animationSpec = tween(240, easing = FastOutSlowInEasing)
                        ),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(bottom = 8.dp)
                ) {
                    ConnectSquareButton(
                        status = session.status,
                        buttonShape = uiState.settings.connectButtonShape,
                        buttonShapeParams = uiState.settings.buttonShapeParams,
                        connectingSpeedDegPerSec = uiState.settings.connectingRotationSpeed,
                        connectedSpeedDegPerSec = uiState.settings.connectedRotationSpeed,
                        outerBoxSize = 76.dp,
                        squareSize = 56.dp,
                        cornerRadius = 16.dp,
                        borderWidth = 1.5.dp,
                        iconSize = 24.dp,
                        spinnerSize = 22.dp,
                        spinnerStrokeWidth = 2.5.dp,
                        elevated = true,
                        testTagName = "mini_connect_toggle_button",
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onToggleConnection()
                        }
                    )
                }
            }
        }
    }

    if (showManualLinkDialog) {
        ManualLinkInputDialog(
            onDismiss = { showManualLinkDialog = false },
            onConfirm = { linkText ->
                showManualLinkDialog = false
                onImportManualLink(linkText)
            }
        )
    }

    // Incoming share / clipboard imports ask for confirmation first: the
    // dialog shows the parsed server or subscription address and the import
    // happens only after the user presses "Add".
    pendingImportText?.let { payload ->
        ImportLinkConfirmDialog(
            payload = payload,
            onDismiss = onConsumePendingImport,
            onConfirm = {
                onConsumePendingImport()
                onImportManualLink(payload)
            }
        )
    }

    renamingSubscription?.let { targetSub ->
        RenameSubscriptionDialog(
            currentName = targetSub.name,
            onDismiss = { renamingSubscription = null },
            onConfirm = { newName ->
                onRenameSubscription(targetSub.id, newName)
                renamingSubscription = null
            }
        )
    }

    if (profilesToDelete.isNotEmpty()) {
        val targets = profilesToDelete
        PredictiveBackAlertDialog(
            onDismissRequest = { profilesToDelete = emptyList() },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = DialogCornerShape,
            title = {
                Text(
                    text = stringResource(
                        if (targets.size == 1) R.string.delete_server_title else R.string.delete_servers_title
                    ),
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Text(
                    text = if (targets.size == 1) {
                        stringResource(R.string.delete_server_text, targets.first().name)
                    } else {
                        stringResource(R.string.delete_servers_text, targets.size)
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteProfiles(targets)
                        profilesToDelete = emptyList()
                    },
                    modifier = Modifier.testTag("delete_server_confirm")
                ) {
                    Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { profilesToDelete = emptyList() }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SubscriptionCardWindow(
    subscription: SubscriptionEntity?,
    profiles: List<ServerProfileEntity>,
    selectedProfile: ServerProfileEntity?,
    testingProfileIds: Set<Long>,
    sessionTrafficBytesFlow: StateFlow<Long>,
    isSyncing: Boolean,
    isListExpanded: Boolean,
    marqueeEnabled: Boolean = false,
    onRefresh: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onDeleteProfiles: (List<ServerProfileEntity>) -> Unit,
    onToggleList: () -> Unit,
    onSelectProfile: (Long) -> Unit,
    onReorderProfiles: (List<Long>) -> Unit,
    onDraggingChange: (Boolean) -> Unit,
    onPingProfile: (ServerProfileEntity) -> Unit,
    onPingAll: () -> Unit,
    onShareProfile: (ServerProfileEntity) -> Unit,
    onShareSubscription: () -> Unit,
    onShareServers: () -> Unit,
    mainListState: LazyListState,
    mainScrollSuppressed: MutableState<Boolean>,
    subscriptionDragState: DragReorderState<SubscriptionEntity>? = null,
    subscriptionPointerRootY: MutableFloatState? = null,
    onSubscriptionDragFinished: (List<Long>?) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    var showCardMenu by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val currentSourceProfiles by rememberUpdatedState(profiles)
    val currentOnReorder by rememberUpdatedState(onReorderProfiles)
    val currentOnDraggingChange by rememberUpdatedState(onDraggingChange)

    val spacingPx = remember(density) { with(density) { 6.dp.toPx() } }
    val defaultRowHeightPx = remember(density) { with(density) { 56.dp.toPx() } }
    val boundaryOvershootPx = remember(density) { with(density) { 18.dp.toPx() } }
    val dragShadowPx = remember(density) { with(density) { 12.dp.toPx() } }

    // Состояние перетаскивания вынесено в ServerDragReorderState: порядок в
    // композиции не меняется, пока палец на экране, строки двигаются только
    // через translationY.
    val dragState = remember {
        ServerDragReorderState(
            scope = scope,
            spacingPx = spacingPx,
            defaultRowHeightPx = defaultRowHeightPx,
            boundaryOvershootPx = boundaryOvershootPx,
            idOf = { it.id },
            onDraggingChanged = { currentOnDraggingChange(it) }
        ).also { it.order = profiles }
    }
    LaunchedEffect(profiles) {
        dragState.onSourceItemsChanged(profiles)
    }
    val displayProfiles = dragState.order

    val cardSelectedProfile = remember(displayProfiles, selectedProfile?.id) {
        displayProfiles.find { it.id == selectedProfile?.id } ?: displayProfiles.firstOrNull()
    }
    val titleText = subscription?.name?.takeIf { it.isNotBlank() }
        ?: cardSelectedProfile?.name?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.label_servers_card_title)

    val isAnyServerPinging = remember(displayProfiles, testingProfileIds) {
        displayProfiles.any { it.id in testingProfileIds }
    }

    val chevronRotationState = animateFloatAsState(
        targetValue = if (isListExpanded) 180f else 0f,
        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
        label = "chevron_rotation"
    )

    // Перетасывание самой карточки (только для подписок; локальная карточка
    // закреплена в конце списка и не таскается).
    val cardDragId = subscription?.id
    val isCardDragged = cardDragId != null && subscriptionDragState?.draggedId == cardDragId
    val cardNeighborOffset = if (cardDragId != null && subscriptionDragState != null) {
        remember(cardDragId) { subscriptionDragState.animatableFor(cardDragId) }
    } else {
        null
    }
    val currentOnSubscriptionDragFinished by rememberUpdatedState(onSubscriptionDragFinished)
    val subscriptionUsedBytes = subscription?.let { it.uploadBytes + it.downloadBytes } ?: 0L
    val subscriptionTotalBytes = subscription?.totalBytes ?: 0L
    val hasQuota = subscriptionTotalBytes > 0L
    val headerProgress = if (hasQuota) {
        (subscriptionUsedBytes.toFloat() / subscriptionTotalBytes.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    DisposableEffect(cardDragId, subscriptionDragState) {
        onDispose {
            if (cardDragId != null) subscriptionDragState?.onRowRemoved(cardDragId)
        }
    }
    val cardDragLift by animateFloatAsState(
        targetValue = if (isCardDragged) 1f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = 600f
        ),
        label = "subscription_drag_lift"
    )

    Surface(
        shape = SubscriptionCardShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
        modifier = modifier
            .widthIn(max = 640.dp)
            .fillMaxWidth()
            .zIndex(if (isCardDragged) 10f else 0f)
            .onSizeChanged { size ->
                if (cardDragId != null) subscriptionDragState?.itemHeights[cardDragId] = size.height
            }
            .graphicsLayer {
                scaleX = 1f + 0.02f * cardDragLift
                scaleY = 1f + 0.02f * cardDragLift
                translationY = when {
                    isCardDragged && subscriptionDragState != null -> subscriptionDragState.dragOffsetY
                    cardNeighborOffset != null -> cardNeighborOffset.value
                    else -> 0f
                }
                shadowElevation = 14f * cardDragLift
                shape = SubscriptionCardShape
                clip = true
            }
            .testTag("bottom_subscription_card_${subscription?.id ?: "local"}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp)
        ) {
            Box {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .tvFocusHighlight(cornerRadius = 14.dp, scaleOnFocus = 1.01f)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(onClick = onToggleList),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = titleText,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = if (marqueeEnabled) TextOverflow.Clip else TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .combinedClickable(
                                onClick = onToggleList,
                                onLongClick = {
                                    if (subscription != null || displayProfiles.isNotEmpty()) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        showCardMenu = true
                                    }
                                }
                            )
                            .then(if (marqueeEnabled) Modifier.basicMarquee(iterations = Int.MAX_VALUE) else Modifier)
                            .testTag("bottom_card_title")
                    )

                    if (subscription != null && subscriptionDragState != null) {
                        val sub = subscription
                        val drag = subscriptionDragState
                        var handleRootY by remember { mutableFloatStateOf(0f) }
                        Box(
                            modifier = Modifier
                                .width(96.dp)
                                .height(40.dp)
                                .onGloballyPositioned { handleRootY = it.positionInRoot().y }
                                .pointerInput(sub.id) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            subscriptionPointerRootY?.floatValue = handleRootY
                                            drag.onDragStart(sub.id)
                                        },
                                        onDrag = { change, dragAmount ->
                                            if (drag.draggedId != sub.id) {
                                                return@detectDragGesturesAfterLongPress
                                            }
                                            change.consume()
                                            val previousTarget = drag.targetIndex
                                            drag.onDrag(dragAmount.y)
                                            subscriptionPointerRootY?.floatValue =
                                                handleRootY + change.position.y
                                            if (drag.targetIndex != previousTarget) {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            }
                                        },
                                        onDragEnd = {
                                            if (drag.draggedId == sub.id) {
                                                val newOrderIds = drag.pendingOrderIds()
                                                drag.beginDrop()
                                                currentOnSubscriptionDragFinished(newOrderIds)
                                            }
                                        },
                                        onDragCancel = {
                                            if (drag.draggedId == sub.id) {
                                                drag.onDragCancel()
                                            }
                                        }
                                    )
                                }
                                .testTag("subscription_drag_handle_${sub.id}"),
                            contentAlignment = Alignment.Center
                        ) {
                            if (hasQuota) {
                                UsageProgressBar(
                                    progressFraction = headerProgress,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    val actionBg = MaterialTheme.colorScheme.surfaceContainer

                    IconButton(
                        onClick = onRefresh,
                        enabled = !isSyncing,
                        modifier = Modifier
                            .size(48.dp)
                            .tvFocusHighlight(cornerRadius = 12.dp, scaleOnFocus = 1.05f)
                            .clip(ActionTileShape)
                            .background(actionBg)
                            .testTag("bottom_refresh_button")
                    ) {
                        if (isSyncing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = stringResource(R.string.action_refresh),
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }

                    IconButton(
                        onClick = onToggleList,
                        modifier = Modifier
                            .size(48.dp)
                            .tvFocusHighlight(cornerRadius = 12.dp, scaleOnFocus = 1.05f)
                            .clip(ActionTileShape)
                            .background(actionBg)
                            .testTag("bottom_toggle_list_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = stringResource(R.string.action_toggle_list),
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.graphicsLayer { rotationZ = chevronRotationState.value }
                        )
                    }
                }

                if (subscription != null || displayProfiles.isNotEmpty()) {
                    DropdownMenu(
                        expanded = showCardMenu,
                        onDismissRequest = { showCardMenu = false },
                        shape = MenuCornerShape,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        if (subscription != null) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.action_rename),
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = stringResource(R.string.action_rename)
                                    )
                                },
                                onClick = {
                                    showCardMenu = false
                                    onRename()
                                },
                                modifier = Modifier.testTag("sub_menu_rename")
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.action_refresh),
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = stringResource(R.string.action_refresh)
                                    )
                                },
                                onClick = {
                                    showCardMenu = false
                                    onRefresh()
                                },
                                modifier = Modifier.testTag("sub_menu_refresh")
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.action_share_subscription),
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = AppIcons.Share,
                                        contentDescription = stringResource(R.string.action_share_subscription)
                                    )
                                },
                                onClick = {
                                    showCardMenu = false
                                    onShareSubscription()
                                },
                                modifier = Modifier.testTag("sub_menu_share_url")
                            )
                        }
                        if (displayProfiles.isNotEmpty()) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.action_share_servers),
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = AppIcons.Share,
                                        contentDescription = stringResource(R.string.action_share_servers)
                                    )
                                },
                                onClick = {
                                    showCardMenu = false
                                    onShareServers()
                                },
                                modifier = Modifier.testTag("sub_menu_share_servers_${subscription?.id ?: "local"}")
                            )
                                if (subscription == null) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = stringResource(R.string.action_delete),
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = MaterialTheme.colorScheme.error
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Default.Delete,
                                                contentDescription = stringResource(R.string.action_delete),
                                                tint = MaterialTheme.colorScheme.error
                                            )
                                        },
                                        onClick = {
                                            showCardMenu = false
                                            onDeleteProfiles(displayProfiles)
                                        },
                                        modifier = Modifier.testTag("sub_menu_delete_servers_local")
                                    )
                                }
                        }
                        if (subscription != null) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.action_delete),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = stringResource(R.string.action_delete),
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                },
                                onClick = {
                                    showCardMenu = false
                                    onDelete()
                                },
                                modifier = Modifier.testTag("sub_menu_delete")
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            SubscriptionTrafficUsageSection(
                subscription = subscription,
                sessionTrafficBytesFlow = sessionTrafficBytesFlow,
                showProgressBar = subscription == null
            )

            AnimatedVisibility(
                visible = isListExpanded,
                enter = expandVertically(
                    animationSpec = tween(durationMillis = 260, easing = LinearOutSlowInEasing),
                    expandFrom = Alignment.Top
                ) + fadeIn(tween(durationMillis = 200, easing = LinearOutSlowInEasing)),
                exit = shrinkVertically(
                    animationSpec = tween(durationMillis = 240, easing = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)),
                    shrinkTowards = Alignment.Top
                ) + fadeOut(tween(durationMillis = 180, easing = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                    )
                    if (displayProfiles.isEmpty()) {
                        Text(
                            text = stringResource(R.string.empty_servers_short),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.label_servers_count, displayProfiles.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )

                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .tvFocusHighlight(cornerRadius = 12.dp, scaleOnFocus = 1.04f)
                                    .clip(ActionTileShape)
                                    .clickable {
                                        if (subscription != null) onShareSubscription() else onShareServers()
                                    }
                                    .padding(vertical = 6.dp)
                                    .testTag("sub_share_button_${subscription?.id ?: "local"}"),
                                contentAlignment = Alignment.Center
                            ) {
                                Surface(
                                    shape = ActionTileShape,
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    border = BorderStroke(
                                        1.dp,
                                        MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Icon(
                                            imageVector = AppIcons.Share,
                                            contentDescription = stringResource(R.string.action_share),
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            text = stringResource(R.string.action_share),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .tvFocusHighlight(cornerRadius = 12.dp, scaleOnFocus = 1.04f)
                                    .clip(ActionTileShape)
                                    .clickable(enabled = !isAnyServerPinging, onClick = onPingAll)
                                    .padding(vertical = 6.dp)
                                    .testTag("sub_ping_all_button_${subscription?.id ?: "local"}"),
                                contentAlignment = Alignment.Center
                            ) {
                                Surface(
                                    shape = ActionTileShape,
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    border = BorderStroke(
                                        1.dp,
                                        MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        if (isAnyServerPinging) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(13.dp),
                                                strokeWidth = 2.dp,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        } else {
                                            Icon(
                                                imageVector = AppIcons.NetworkCheck,
                                                contentDescription = stringResource(R.string.action_ping_servers),
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                        Text(
                                            text = stringResource(R.string.action_ping_servers),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                        }

                        val innerScrollState = rememberScrollState()
                        val needsInnerScroll = displayProfiles.size > 5
                        val containerTopPx = remember { mutableFloatStateOf(0f) }
                        val containerHeightPx = remember { mutableFloatStateOf(0f) }
                        val pointerRootY = remember { mutableFloatStateOf(0f) }
                        val listContainerModifier = if (needsInnerScroll) {
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 360.dp)
                                .onGloballyPositioned {
                                    containerTopPx.floatValue = it.positionInRoot().y
                                    containerHeightPx.floatValue = it.size.height.toFloat()
                                }
                                // A touch on the scrollable inner list while the
                                // main list is still flinging: stop the main list
                                // and let this gesture belong to the inner list.
                                // If the main list was standing, nothing is blocked
                                // and overscroll still transfers to it.
                                .pointerInput(mainListState) {
                                    awaitEachGesture {
                                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                        if (!dragState.isDragging && mainListState.isScrollInProgress) {
                                            scope.launch { mainListState.stopScroll() }
                                            mainScrollSuppressed.value = true
                                            try {
                                                waitForUpOrCancellation(pass = PointerEventPass.Initial)
                                            } finally {
                                                mainScrollSuppressed.value = false
                                            }
                                        }
                                    }
                                }
                                .verticalScroll(innerScrollState, enabled = !dragState.isDragging)
                        } else {
                            Modifier.fillMaxWidth()
                        }

                        // Автопрокрутка внутреннего списка у краёв при перетаскивании.
                        val autoScrollEdgePx = remember(density) { with(density) { 48.dp.toPx() } }
                        val autoScrollSpeedPx = remember(density) { with(density) { 300.dp.toPx() } }
                        LaunchedEffect(dragState.draggedId, needsInnerScroll) {
                            if (dragState.draggedId == null || !needsInnerScroll) return@LaunchedEffect
                            var lastFrame = withFrameNanos { it }
                            while (true) {
                                val frame = withFrameNanos { it }
                                val dt = (frame - lastFrame) / 1_000_000_000f
                                lastFrame = frame
                                val top = containerTopPx.floatValue
                                val bottom = top + containerHeightPx.floatValue
                                val pointerY = pointerRootY.floatValue
                                val speed = when {
                                    pointerY - top < autoScrollEdgePx ->
                                        -autoScrollSpeedPx * (1f - ((pointerY - top) / autoScrollEdgePx).coerceIn(0f, 1f))
                                    bottom - pointerY < autoScrollEdgePx ->
                                        autoScrollSpeedPx * (1f - ((bottom - pointerY) / autoScrollEdgePx).coerceIn(0f, 1f))
                                    else -> 0f
                                }
                                if (speed != 0f && dt > 0f) {
                                    val consumed = innerScrollState.dispatchRawDelta(speed * dt)
                                    if (consumed != 0f) dragState.onScrolled(consumed)
                                }
                            }
                        }

                        Column(
                            modifier = listContainerModifier,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            displayProfiles.forEach { profile ->
                                key(profile.id) {
                                    val isSelected = profile.id == selectedProfile?.id
                                    val isTestingPing = profile.id in testingProfileIds
                                    val isDragged = dragState.draggedId == profile.id

                                    val selectedProgress by animateFloatAsState(
                                        targetValue = if (isSelected) 1f else 0f,
                                        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                                        label = "server_selected_progress"
                                    )
                                    // Один пружинный источник подъёма: масштаб, тень и рамка.
                                    val dragLift by animateFloatAsState(
                                        targetValue = if (isDragged) 1f else 0f,
                                        animationSpec = spring(
                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                            stiffness = 600f
                                        ),
                                        label = "server_drag_lift"
                                    )
                                    val dragScale = 1f + 0.03f * dragLift

                                    val neighborOffset = remember(profile.id) { dragState.animatableFor(profile.id) }
                                    var rowRootY by remember { mutableFloatStateOf(0f) }

                                    // Строка ушла из композиции — сбрасываем перетаскивание.
                                    DisposableEffect(profile.id) {
                                        onDispose { dragState.onRowRemoved(profile.id) }
                                    }

                                    val selectedRowBg = MaterialTheme.colorScheme.primary
                                        .copy(alpha = 0.16f)
                                        .compositeOver(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    val rowBgColor = lerp(
                                        MaterialTheme.colorScheme.surfaceContainer,
                                        selectedRowBg,
                                        selectedProgress
                                    )
                                    val rowTitleColor = lerp(
                                        MaterialTheme.colorScheme.onSurface,
                                        MaterialTheme.colorScheme.primary,
                                        selectedProgress
                                    )
                                    val rowInteractionSource = remember(profile.id) { MutableInteractionSource() }

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .zIndex(if (isDragged) 10f else 0f)
                                            .onSizeChanged { dragState.itemHeights[profile.id] = it.height }
                                            .onGloballyPositioned { rowRootY = it.positionInRoot().y }
                                            .pointerInput(profile.id) {
                                                detectDragGesturesAfterLongPress(
                                                    onDragStart = {
                                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        dragState.onDragStart(profile.id)
                                                    },
                                                    onDrag = { change, dragAmount ->
                                                        if (dragState.draggedId != profile.id) {
                                                            return@detectDragGesturesAfterLongPress
                                                        }
                                                        change.consume()
                                                        val previousTarget = dragState.targetIndex
                                                        dragState.onDrag(dragAmount.y)
                                                        pointerRootY.floatValue = rowRootY + change.position.y
                                                        if (dragState.targetIndex != previousTarget) {
                                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        }
                                                    },
                                                    onDragEnd = {
                                                        if (dragState.draggedId == profile.id) {
                                                            val newOrderIds = dragState.pendingOrderIds()
                                                            dragState.beginDrop()
                                                            val oldOrderIds = currentSourceProfiles.map { it.id }
                                                            if (newOrderIds != null &&
                                                                newOrderIds.size > 1 &&
                                                                newOrderIds != oldOrderIds
                                                            ) {
                                                                currentOnReorder(newOrderIds)
                                                            }
                                                        }
                                                    },
                                                    onDragCancel = {
                                                        if (dragState.draggedId == profile.id) {
                                                            dragState.onDragCancel()
                                                        }
                                                    }
                                                )
                                            }
                                            .clickable(
                                                interactionSource = rowInteractionSource,
                                                indication = if (isDragged) null else ripple(),
                                                enabled = !dragState.isDragging
                                            ) {
                                                onSelectProfile(profile.id)
                                            }
                                            .graphicsLayer {
                                                scaleX = dragScale
                                                scaleY = dragScale
                                                translationY = if (isDragged) dragState.dragOffsetY else neighborOffset.value
                                                shadowElevation = dragShadowPx * dragLift
                                                shape = ServerRowShape
                                                clip = true
                                            }
                                            .tvFocusHighlight(cornerRadius = 16.dp, scaleOnFocus = 1.015f)
                                            .border(
                                                width = 1.5.dp,
                                                color = MaterialTheme.colorScheme.primary
                                                    .copy(alpha = 0.7f * dragLift),
                                                shape = ServerRowShape
                                            )
                                            .drawBehind { drawRect(rowBgColor) }
                                            .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
                                            .testTag("server_list_item_${profile.id}"),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .padding(vertical = 4.dp)
                                        ) {
                                            Text(
                                                text = profile.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = rowTitleColor,
                                                maxLines = 1,
                                                overflow = if (marqueeEnabled && isSelected) TextOverflow.Clip else TextOverflow.Ellipsis,
                                                modifier = if (marqueeEnabled && isSelected) {
                                                    Modifier.basicMarquee(iterations = Int.MAX_VALUE)
                                                } else {
                                                    Modifier
                                                }
                                            )
                                            val transportLabel = if (profile.protocol == VpnProtocol.HYSTERIA2) {
                                                TransportType.QUIC.value
                                            } else {
                                                profile.transport.value
                                            }
                                            Text(
                                                text = "${profile.protocol.scheme} $transportLabel",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }

                                        IconButton(
                                            onClick = { onShareProfile(profile) },
                                            modifier = Modifier
                                                .size(48.dp)
                                                .tvFocusHighlight(cornerRadius = 12.dp, scaleOnFocus = 1.05f)
                                                .clip(ActionTileShape)
                                                .testTag("server_share_button_${profile.id}")
                                        ) {
                                            Icon(
                                                imageVector = AppIcons.Share,
                                                contentDescription = stringResource(R.string.action_share_server),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }

                                        ServerPingPill(
                                            latencyMs = profile.latencyMs,
                                            isTesting = isTestingPing,
                                            onClick = { onPingProfile(profile) },
                                            testTagName = "server_ping_button_${profile.id}"
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UsageProgressBar(
    progressFraction: Float,
    modifier: Modifier = Modifier
) {
    val animatedProgressState = animateFloatAsState(
        targetValue = progressFraction,
        animationSpec = tween(durationMillis = 500, easing = FastOutSlowInEasing),
        label = "usage_progress"
    )
    LinearProgressIndicator(
        progress = { animatedProgressState.value },
        modifier = modifier
            .height(8.dp)
            .clip(ProgressTrackShape)
            .testTag("bottom_usage_progress"),
        color = MaterialTheme.colorScheme.primary,
        trackColor = MaterialTheme.colorScheme.surfaceContainer,
        strokeCap = StrokeCap.Round,
        drawStopIndicator = {}
    )
}

@Composable
private fun SubscriptionTrafficUsageSection(
    subscription: SubscriptionEntity?,
    sessionTrafficBytesFlow: StateFlow<Long>,
    showProgressBar: Boolean = true
) {
    // Only the local profile card (subscription == null) needs live 1s session byte updates;
    // subscription cards read their static quota values without subscribing to live traffic ticks.
    val usedBytes = if (subscription != null) {
        subscription.uploadBytes + subscription.downloadBytes
    } else {
        val liveSessionBytes by sessionTrafficBytesFlow.collectAsStateWithLifecycle()
        liveSessionBytes
    }
    val totalBytes = subscription?.totalBytes ?: 0L
    val hasQuota = totalBytes > 0L
    val progress = if (hasQuota) (usedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
    val expireText = remember(subscription?.expireTimestampSec) {
        subscription?.expireTimestampSec?.let { formatExpireDate(it) }.orEmpty()
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showProgressBar) {
            UsageProgressBar(
                progressFraction = progress,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (hasQuota) {
                    "${formatBytes(usedBytes)} / ${formatBytes(totalBytes)}"
                } else {
                    formatBytes(usedBytes)
                },
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (expireText.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.label_expire_until, expireText),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("sub_expire_date")
                    )
                }
                Text(
                    text = if (hasQuota) {
                        "${(progress * 100f).roundToInt()}%"
                    } else {
                        stringResource(R.string.label_usage_unlimited)
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun ServerPingPill(
    latencyMs: Long?,
    isTesting: Boolean,
    onClick: () -> Unit,
    testTagName: String
) {
    val accentColor = when {
        isTesting -> MaterialTheme.colorScheme.primary
        latencyMs != null -> latencyBadgeColor(latencyMs)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val pillBg = when {
        isTesting -> MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
        latencyMs != null -> latencyBadgeColor(latencyMs).copy(alpha = 0.16f)
        else -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .tvFocusHighlight(cornerRadius = 12.dp, scaleOnFocus = 1.05f)
            .clip(ActionTileShape)
            .clickable(enabled = !isTesting, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp)
            .testTag(testTagName),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = ActionTileShape,
            color = pillBg
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (isTesting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        strokeWidth = 2.dp,
                        color = accentColor
                    )
                    Text(
                        text = "…",
                        style = MaterialTheme.typography.labelSmall,
                        color = accentColor
                    )
                } else {
                    Icon(
                        imageVector = AppIcons.NetworkCheck,
                        contentDescription = stringResource(R.string.action_test_delay),
                        tint = accentColor,
                        modifier = Modifier.size(14.dp)
                    )
                    val label = when {
                        latencyMs == null -> stringResource(R.string.action_test_delay)
                        latencyMs < 0L -> "ERR"
                        else -> "${latencyMs} ms"
                    }
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = accentColor,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
