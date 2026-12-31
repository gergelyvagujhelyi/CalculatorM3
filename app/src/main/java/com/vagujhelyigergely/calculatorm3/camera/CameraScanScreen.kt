@file:OptIn(
    ExperimentalSharedTransitionApi::class,
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class
)

package com.vagujhelyigergely.calculatorm3.camera

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.text.format.Formatter
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.ui.platform.testTag
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import android.util.Log
import android.view.WindowManager
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.noties.markwon.Markwon
import io.noties.markwon.ext.latex.JLatexMathPlugin
import io.noties.markwon.inlineparser.MarkwonInlineParserPlugin
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import com.vagujhelyigergely.calculatorm3.R
import com.vagujhelyigergely.calculatorm3.numberSeparators
import com.vagujhelyigergely.calculatorm3.ai.AiModel
import com.vagujhelyigergely.calculatorm3.ai.ScanQuality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File


@Composable
fun CameraScanScreen(
    viewModel: ScanViewModel,
    /** What the AI menu opened this window for: a picture source, or the settings page. */
    entry: AiEntry,
    /** An AI history entry to solve again once the window is ready (Solve again), by id. */
    rerunId: String? = null,
    /** A saved answer to open, to ask about it (Ask about this, in AI history), by id. */
    answerId: String? = null,
    /** The "Show AI button" setting (AI settings), and how to change it. */
    showAiButton: Boolean = true,
    onShowAiButtonChange: (Boolean) -> Unit = {},
    onExpressionRecognized: (String) -> Unit,
    /** The calculator's own answer to typed text, if it's plain arithmetic (the Type screen). */
    instantAnswer: (String) -> InstantAnswer? = { null },
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    // Model whose download is queued behind the notification-permission flow. Saveable (an enum is
    // Serializable) so rotating while the system permission prompt is open doesn't drop it — the
    // launcher callback is redelivered to the recreated screen and must still find the model.
    var pendingDownloadModel by rememberSaveable { mutableStateOf<AiModel?>(null) }
    var showNotifRationale by rememberSaveable { mutableStateOf(false) }
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        // Start the queued download regardless of the result — the notification only shows
        // progress; the download itself runs either way.
        pendingDownloadModel?.let { viewModel.startDownload(it) }
        pendingDownloadModel = null
    }
    // Start a model download. On Android 13+ without notification permission, first explain why
    // we ask (the download is large and runs in a background service with a progress
    // notification), then request it. Pre-Tiramisu or already-granted: download straight away.
    val startDownloadWithNotifPrompt: (AiModel) -> Unit = { model ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownloadModel = model
            showNotifRationale = true
        } else {
            viewModel.startDownload(model)
        }
    }
    // Launches the AppAuth Custom Tab for HuggingFace sign-in; the returned Intent carries
    // the authorization code, which the ViewModel exchanges for a token.
    val signInLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result -> viewModel.onSignInResult(result.data) }

    // Initialize on a genuine screen entry only — NOT on every rotation. The ScanViewModel is
    // Activity-scoped, so a config change recreates this Composable while the ViewModel keeps its
    // in-flight Processing/Success state; re-running initialize() then would reset the screen and
    // reopen the camera. rememberSaveable survives rotation but is dropped when the screen
    // leaves composition, so a real reopen still re-initializes. The extra Idle check covers process
    // death, which restores the saved flag but recreates the ViewModel fresh (uiState == Idle).
    var didInitialize by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!didInitialize) {
            didInitialize = true
            viewModel.updateTypedProblem("") // a fresh open starts with an empty Type screen
            viewModel.initialize(entry, rerunId = rerunId, answerId = answerId)
        } else if (viewModel.uiState is ScanUiState.Idle) {
            viewModel.initialize(entry, resumed = true)
        }
    }

    if (showNotifRationale) {
        // Proceed with the queued download whether the user allows, declines, or dismisses.
        val proceedWithoutPermission = {
            showNotifRationale = false
            pendingDownloadModel?.let { viewModel.startDownload(it) }
            pendingDownloadModel = null
        }
        AlertDialog(
            onDismissRequest = proceedWithoutPermission,
            icon = { Icon(Icons.Filled.Notifications, contentDescription = null) },
            title = { Text(stringResource(R.string.notif_permission_title)) },
            text = { Text(stringResource(R.string.notif_permission_rationale)) },
            confirmButton = {
                TextButton(onClick = {
                    showNotifRationale = false
                    // The rationale is only shown on Android 13+ (startDownloadWithNotifPrompt),
                    // where POST_NOTIFICATIONS exists; the else is a defensive fallback.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        proceedWithoutPermission()
                    }
                }) { Text(stringResource(R.string.notif_permission_allow)) }
            },
            dismissButton = {
                TextButton(onClick = proceedWithoutPermission) {
                    Text(stringResource(R.string.not_now))
                }
            }
        )
    }

    // Keep screen on while the user is actively waiting in-app (model load / inference).
    // Downloads run in a WorkManager foreground service with their own notification,
    // so they survive the screen turning off and don't need this.
    val keepScreenOn = viewModel.uiState is ScanUiState.ModelLoading ||
        viewModel.uiState is ScanUiState.PreparingModel ||
        viewModel.uiState is ScanUiState.Processing ||
        viewModel.followUp is ScanViewModel.FollowUpUi.Answering ||
        viewModel.followUp is ScanViewModel.FollowUpUi.LoadingModel

    // Questions about the answer on screen, under any answer that takes them.
    val questions: @Composable () -> Unit = {
        val answer = viewModel.currentAnswer
        if (answer != null && answer.outcome != AiHistoryOutcome.FAILED) {
            FollowUpSection(
                thread = answer.followUps,
                state = viewModel.followUp,
                left = viewModel.followUpsLeft,
                onAsk = { viewModel.askFollowUp(it) },
                onStop = { viewModel.stopFollowUp() },
                onSolveAgain = { viewModel.solveAnswerAgain() }
            )
        }
    }
    val activity = context as? android.app.Activity
    DisposableEffect(keepScreenOn) {
        if (keepScreenOn) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Stop inference when the app is genuinely backgrounded (Home / app-switch) so generation and
    // the GPU engine don't keep running off-screen and drain the battery while forgotten. Guarded
    // by isChangingConfigurations: a rotation also fires ON_STOP, and stopping there would undo the
    // rotation state-preservation. Inference only starts once the Activity is RESUMED again, so an
    // ON_STOP during a scan is always a real background, never the camera/gallery round-trip.
    // Unwrap the context to find the hosting ComponentActivity. A direct cast can be null when the
    // Compose context is a ContextWrapper (e.g. ContextThemeWrapper), which would silently disable
    // this safeguard, so walk the wrapper chain instead.
    val lifecycleActivity = remember(context) {
        var ctx: Context? = context
        while (ctx is ContextWrapper && ctx !is ComponentActivity) ctx = ctx.baseContext
        ctx as? ComponentActivity
    }
    DisposableEffect(lifecycleActivity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && lifecycleActivity?.isChangingConfigurations == false) {
                Log.i("CameraScanScreen", "background ON_STOP -> stopInference")
                viewModel.stopInference()
            }
            // Back in front within the grace period: keep the model that's still loaded.
            if (event == Lifecycle.Event.ON_START) viewModel.cancelPendingRelease()
        }
        lifecycleActivity?.lifecycle?.addObserver(observer)
        onDispose {
            lifecycleActivity?.lifecycle?.removeObserver(observer)
            // The AI window closed (or a rotation recreates it, whose ON_START above keeps the
            // model): free a model kept warm once the grace period is over.
            viewModel.releaseAfterGrace()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false
        )
    ) {
        // The dialog fills the screen between the system bars, so dimming what's behind it only
        // shows in the bars: grey in light mode, with white icons, since a dimming window takes
        // over the bars' appearance. Without the dim, the app's own window keeps the bars, which
        // already match the theme.
        val dialogView = LocalView.current
        SideEffect {
            (dialogView.parent as? DialogWindowProvider)?.window
                ?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surface
        ) {
            // One SharedTransitionLayout + AnimatedContent drive every state change: states
            // cross-fade/scale into each other and tagged elements (the close button, the hero
            // icon/title, the answer card) morph across states instead of cutting. The content
            // key is coarse so streaming/progress updates (new Processing/Downloading instances
            // on every token/byte) recompose in place rather than replaying the transition.
            SharedTransitionLayout {
                AnimatedContent(
                    targetState = viewModel.uiState,
                    contentKey = { it.screenKey() },
                    transitionSpec = {
                        (fadeIn(animationSpec = tween(240)) +
                            scaleIn(initialScale = 0.94f, animationSpec = tween(240))) togetherWith
                            fadeOut(animationSpec = tween(160))
                    },
                    label = "scanState"
                ) { state ->
                    CompositionLocalProvider(
                        LocalSharedTransitionScope provides this@SharedTransitionLayout,
                        LocalAiVisibilityScope provides this@AnimatedContent
                    ) {
                        when (state) {
                            is ScanUiState.Idle -> StatusContent(
                                title = stringResource(R.string.initializing),
                                subtitle = null,
                                onDismiss = onDismiss
                            )
                            is ScanUiState.ModelLoading -> ModelLoadingContent(
                                startTimeMs = state.startTimeMs,
                                onDismiss = onDismiss
                            )
                            is ScanUiState.PreparingModel -> ModelPreparingContent(
                                isUpdate = state.isUpdate,
                                startTimeMs = state.startTimeMs,
                                onDismiss = onDismiss
                            )
                            is ScanUiState.Capturing -> CameraContent(
                                // SETTINGS never reaches Capturing; treat it as the camera anyway.
                                fromGallery = viewModel.entry == AiEntry.GALLERY,
                                autoLaunch = state.autoLaunch,
                                onLaunched = { viewModel.onCaptureLaunched() },
                                onPhotoCaptured = { path -> viewModel.onPhotoCaptured(path) },
                                onCaptureError = { msg -> viewModel.onCaptureError(msg) },
                                onPickedImageUnreadable = { viewModel.onPickedImageUnreadable() },
                                onDismiss = onDismiss
                            )
                            is ScanUiState.Typing -> {
                                val text = viewModel.typedProblem
                                val instant = remember(text) { instantAnswer(viewModel.plainNumbers(text)) }
                                TypeContent(
                                    text = text,
                                    onTextChange = { viewModel.updateTypedProblem(it) },
                                    instantAnswer = instant?.display,
                                    onUseInstant = {
                                        instant?.let { onExpressionRecognized(it.value) }
                                        onDismiss()
                                    },
                                    onSolve = { viewModel.onTextSubmitted(text) },
                                    onDismiss = onDismiss
                                )
                            }
                            is ScanUiState.Drawing -> WriteContent(
                                strokes = viewModel.strokes,
                                canRedo = viewModel.canRedo,
                                stylusOnly = viewModel.stylusOnly,
                                onStroke = { viewModel.addStroke(it) },
                                onErase = { point, radius -> viewModel.eraseAt(point, radius) },
                                onStylusSeen = { viewModel.onStylusSeen() },
                                onUndo = { viewModel.undo() },
                                onRedo = { viewModel.redo() },
                                onClear = { viewModel.clearInk() },
                                onSolve = { viewModel.onDrawingSubmitted() },
                                onDismiss = onDismiss
                            )
                            is ScanUiState.Processing -> ProcessingContent(
                                // Typed and drawn problems: no photo, and the answer starts in seconds.
                                fromText = viewModel.entry == AiEntry.TYPE || viewModel.entry == AiEntry.WRITE,
                                partialRaw = state.partialRaw,
                                translating = state.translating,
                                onStop = { viewModel.stopInference(leaving = false) },
                                onDismiss = onDismiss
                            )
                            is ScanUiState.Success -> if (state.steps != null) StepsSuccessContent(
                                steps = state.steps,
                                elapsedText = stringResource(R.string.recognized_in, formatElapsed(state.elapsedMs)),
                                onUse = {
                                    onExpressionRecognized(state.steps.usableAnswer)
                                    onDismiss()
                                },
                                // Edit (typed), Draw again (drawn) or Retry (another photo).
                                onEdit = {
                                    when (viewModel.entry) {
                                        AiEntry.WRITE -> viewModel.drawAgain()
                                        AiEntry.TYPE -> viewModel.editTypedProblem()
                                        else -> viewModel.retry()
                                    }
                                },
                                onDismiss = onDismiss,
                                source = viewModel.entry,
                                onFixAsText = { viewModel.fixAsText(state.steps.problem) },
                                extra = questions
                            ) else SuccessContent(
                                extra = questions,
                                answer = state.answer,
                                rawResponse = state.rawResponse,
                                elapsedMs = state.elapsedMs,
                                onUse = {
                                    onExpressionRecognized(state.answer)
                                    onDismiss()
                                },
                                onRetry = { viewModel.retry() },
                                onDismiss = onDismiss
                            )
                            is ScanUiState.Error -> ErrorContent(
                                message = state.message,
                                rawResponse = state.rawResponse,
                                checkOutput = state.checkOutput,
                                onRetry = { viewModel.retry() },
                                onDismiss = onDismiss,
                                extra = if (state.checkOutput) questions else ({})
                            )
                            is ScanUiState.ModelUnusable -> ModelUnusableContent(
                                model = state.model,
                                missing = state.missing,
                                detail = state.detail,
                                onRedownload = {
                                    viewModel.redownload(state.model, startDownloadWithNotifPrompt)
                                },
                                onRetry = { viewModel.retry() },
                                onDismiss = onDismiss
                            )
                            is ScanUiState.FirstTimeWarning -> FirstTimeWarningContent(
                                onContinue = { viewModel.showModelSelection() },
                                onDismiss = onDismiss
                            )
                            is ScanUiState.MobileDataWarning -> MobileDataWarningContent(
                                model = state.model,
                                onContinue = { viewModel.confirmMobileDataDownload(state.model) },
                                onCancel = { viewModel.showModelSelection() },
                                onDismiss = onDismiss
                            )
                            is ScanUiState.AuthError -> AuthErrorContent(
                                httpCode = state.httpCode,
                                model = state.model,
                                onRetry = { startDownloadWithNotifPrompt(state.model) },
                                onReauth = { viewModel.showSignIn(state.model) },
                                onDismiss = onDismiss
                            )
                            is ScanUiState.SignInRequired -> SignInContent(
                                model = state.model,
                                onSignIn = { signInLauncher.launch(viewModel.signInIntentFor(state.model)) },
                                onDismiss = onDismiss
                            )
                            is ScanUiState.Authenticating -> StatusContent(
                                title = stringResource(R.string.signing_in),
                                subtitle = null,
                                onDismiss = onDismiss
                            )
                            is ScanUiState.Downloading -> DownloadingContent(
                                currentFile = state.currentFile,
                                downloadedBytes = state.downloadedBytes,
                                totalBytes = state.totalBytes,
                                fileIndex = state.fileIndex,
                                fileCount = state.fileCount,
                                onCancel = { viewModel.cancelDownload() },
                                onDismiss = onDismiss
                            )
                            is ScanUiState.DownloadComplete -> StatusContent(
                                title = stringResource(R.string.download_complete),
                                subtitle = stringResource(R.string.model_loading),
                                onDismiss = onDismiss,
                                icon = Icons.Default.CheckCircle,
                                loading = false
                            )
                            is ScanUiState.ModelSelection -> ModelSelectionContent(
                                selectedModel = state.selectedModel,
                                downloadedModels = state.downloadedModels,
                                deviceRamGb = state.deviceRamGb,
                                scanQuality = viewModel.scanQuality,
                                onScanQualityChange = { viewModel.updateScanQuality(it) },
                                onSelectModel = { viewModel.selectModel(it) },
                                onDownloadModel = startDownloadWithNotifPrompt,
                                onDismiss = onDismiss,
                                showAiButton = showAiButton,
                                onShowAiButtonChange = onShowAiButtonChange,
                                answerLanguageChoice = viewModel.answerLanguageChoice,
                                answerInAppLanguage = viewModel.answerInAppLanguage,
                                appLanguageName = viewModel.appLanguageNativeName,
                                translationDownloadSize = viewModel.translationDownloadSize,
                                translationStatus = viewModel.translationStatus,
                                onAnswerInAppLanguageChange = { viewModel.updateAnswerInAppLanguage(it) }
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Coarse, stable identity per screen so [AnimatedContent] only animates real screen
 * changes. Crucially, Processing and Downloading collapse to a single key each: their
 * state object is replaced on every streamed token / progress tick, and we don't want
 * the enter/exit transition to replay each time.
 */
private fun ScanUiState.screenKey(): Any = when (this) {
    is ScanUiState.Idle -> "idle"
    is ScanUiState.ModelLoading -> "modelLoading"
    is ScanUiState.PreparingModel -> "preparingModel"
    is ScanUiState.Capturing -> "capturing"
    is ScanUiState.Typing -> "typing"
    is ScanUiState.Drawing -> "drawing"
    is ScanUiState.Processing -> "processing"
    is ScanUiState.Success -> "success"
    is ScanUiState.Error -> "error"
    is ScanUiState.ModelUnusable -> "modelUnusable"
    is ScanUiState.ModelSelection -> "modelSelection"
    is ScanUiState.Downloading -> "downloading"
    is ScanUiState.DownloadComplete -> "downloadComplete"
    is ScanUiState.SignInRequired -> "signIn"
    is ScanUiState.Authenticating -> "authenticating"
    is ScanUiState.AuthError -> "authError"
    is ScanUiState.FirstTimeWarning -> "firstTime"
    is ScanUiState.MobileDataWarning -> "mobileData"
}

/** Elapsed time counter that updates every second. */
@Composable
private fun ElapsedTimeText(startTimeMs: Long) {
    var elapsed by remember { mutableLongStateOf(0L) }
    LaunchedEffect(startTimeMs) {
        while (true) {
            elapsed = (System.currentTimeMillis() - startTimeMs) / 1000
            delay(1000)
        }
    }
    Text(
        text = "${elapsed}s",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** Generic centered status screen: a hero (expressive loader or icon) plus optional subtitle. */
@Composable
private fun StatusContent(
    title: String,
    subtitle: String?,
    onDismiss: () -> Unit,
    icon: ImageVector? = null,
    loading: Boolean = true
) {
    AiStateScaffold(onDismiss = onDismiss) {
        AiHero(
            title = title,
            subtitle = subtitle,
            icon = icon,
            loading = loading,
            modifier = Modifier
                .align(Alignment.Center)
                .verticalScroll(rememberScrollState())
                .padding(32.dp)
        )
    }
}

/** The one-time model preparation after an AI engine update (or a fresh download). */
@Composable
internal fun ModelPreparingContent(isUpdate: Boolean, startTimeMs: Long, onDismiss: () -> Unit) {
    AiStateScaffold(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .verticalScroll(rememberScrollState())
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AiHero(
                title = stringResource(
                    if (isUpdate) R.string.model_format_update_title else R.string.model_preparing_title
                ),
                subtitle = stringResource(R.string.model_preparing_hint),
                loading = true
            )
            ElapsedTimeText(startTimeMs = startTimeMs)
        }
    }
}

@Composable
private fun ModelLoadingContent(startTimeMs: Long, onDismiss: () -> Unit) {
    AiStateScaffold(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .verticalScroll(rememberScrollState())
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AiHero(
                title = stringResource(R.string.model_loading),
                subtitle = stringResource(R.string.model_loading_hint),
                loading = true
            )
            ElapsedTimeText(startTimeMs = startTimeMs)
        }
    }
}

@Composable
internal fun ProcessingContent(
    partialRaw: String,
    onStop: () -> Unit,
    onDismiss: () -> Unit,
    /** A typed problem: there's no photo to process, and the answer starts within seconds. */
    fromText: Boolean = false,
    /** Solved; translating the steps into the app's language ([partialRaw] is the translation). */
    translating: Boolean = false
) {
    val isGenerating = partialRaw.isNotEmpty()
    // The hero says "Solving…" once text streams, and from the start for a typed problem.
    val solving = isGenerating || fromText || translating
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    // Landscape has a short viewport, and the streaming card grows as tokens arrive. Cap it to a
    // fraction of the available height (instead of a fixed 300dp) and drop the hero, so the HUD and
    // Stop button always stay on screen — otherwise the growing card pushes Stop off in landscape.
    val cardMaxHeight = if (isLandscape) (configuration.screenHeightDp * 0.45f).dp else 300.dp

    AiStateScaffold(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (isLandscape) 12.dp else 20.dp)
        ) {
            if (!isLandscape) {
                AiHero(
                    title = when {
                        translating -> stringResource(R.string.ai_translating)
                        solving -> stringResource(R.string.camera_generating)
                        else -> stringResource(R.string.camera_processing_image)
                    },
                    subtitle = if (solving) null else stringResource(R.string.processing_image_hint),
                    icon = Icons.Default.Psychology,
                    pulsing = true
                )
            }

            // One card spans the whole "answer" lifecycle: a shimmering skeleton while the
            // model prefills the image (no tokens yet), then the live streaming text. Tagged
            // as the shared "answer-card" so it morphs straight into the Success result card.
            // Follow the text as it grows (after layout, so the new end is known), unless the
            // user has scrolled back to read: then wait until they return to the end. Jump
            // rather than animate, so animations restarted on every update don't stutter.
            val scrollState = rememberScrollState()
            val follower = rememberEndFollower(scrollState)
            LaunchedEffect(scrollState) {
                snapshotFlow { scrollState.maxValue }.collect {
                    if (follower.following) scrollState.scrollTo(it)
                }
            }
            AiCard(
                modifier = Modifier
                    // Measured after Stop, so on a short screen with large text the card gives way.
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .heightIn(max = cardMaxHeight)
                    .aiSharedBounds("answer-card")
                    .animateContentSize()
            ) {
                if (isGenerating) {
                    Text(
                        text = partialRaw,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .padding(16.dp)
                            .verticalScroll(scrollState)
                    )
                } else {
                    ShimmerLines(modifier = Modifier.padding(16.dp))
                }
            }

            // Abort a slow or wrong generation and return to capture. Stop is prompt during token
            // generation; during the initial image prefill it takes effect at the next boundary.
            OutlinedButton(onClick = onStop) {
                Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.stop))
            }
        }
    }
}

/**
 * The picture source the AI menu was opened for: the system camera, or the photo picker if
 * [fromGallery]. With [autoLaunch] it opens straight away (then reports [onLaunched]); backing out
 * of a source opened that way closes the window, since the user never saw this screen. Otherwise
 * it shows one button for the source, and backing out stays here.
 */
@Composable
private fun CameraContent(
    fromGallery: Boolean,
    autoLaunch: Boolean,
    onLaunched: () -> Unit,
    onPhotoCaptured: (String) -> Unit,
    onCaptureError: (String) -> Unit,
    onPickedImageUnreadable: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Path of the file the system camera writes into. Saveable so it survives the
    // activity being recreated while the camera is foreground (memory pressure) —
    // otherwise the returned photo would be dropped and the scan lost.
    var pendingPhotoPath by rememberSaveable { mutableStateOf<String?>(null) }
    // Whether the source now open was opened automatically (see the doc above).
    var openedAutomatically by rememberSaveable { mutableStateOf(false) }
    val onBackedOut = { if (openedAutomatically) onDismiss() }

    val takePhotoLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success ->
        val file = pendingPhotoPath?.let { File(it) }
        pendingPhotoPath = null
        if (success && file != null) {
            onPhotoCaptured(file.absolutePath)
        } else {
            // Cancelled or failed — discard the empty file.
            file?.delete()
            onBackedOut()
        }
    }

    val pickImageLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val path = copyUriToCache(context, uri)
                if (path != null) onPhotoCaptured(path)
                else onPickedImageUnreadable()
            }
        } else {
            onBackedOut()
        }
    }

    val openSource: (automatic: Boolean) -> Unit = { automatic ->
        openedAutomatically = automatic
        try {
            if (fromGallery) {
                pickImageLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            } else {
                val file = File(context.cacheDir, "scan_${System.currentTimeMillis()}.jpg")
                pendingPhotoPath = file.absolutePath
                takePhotoLauncher.launch(fileProviderUri(context, file))
            }
        } catch (e: android.content.ActivityNotFoundException) {
            // No camera app (or picker) on the device.
            pendingPhotoPath?.let { File(it).delete() }
            pendingPhotoPath = null
            onCaptureError(e.message ?: e.javaClass.simpleName)
        }
    }

    LaunchedEffect(autoLaunch) {
        if (autoLaunch) {
            onLaunched()
            openSource(true)
        }
    }

    AiStateScaffold(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            val icon = if (fromGallery) Icons.Default.PhotoLibrary else Icons.Default.PhotoCamera
            AiHero(title = stringResource(R.string.scan_hint), icon = icon)
            Spacer(modifier = Modifier.height(12.dp))
            Button(onClick = { openSource(false) }, modifier = Modifier.fillMaxWidth()) {
                Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(
                        if (fromGallery) R.string.choose_from_gallery else R.string.take_photo
                    )
                )
            }
        }
    }
}

/**
 * Fast / Balanced / Accurate: how much detail the model takes from the photo
 * ([ScanQuality]). Applies from the next scan. Shown disabled, with a note instead of the
 * hint, when the selected model doesn't support it (![enabled]).
 */
@Composable
internal fun ScanQualitySwitch(
    quality: ScanQuality,
    enabled: Boolean = true,
    onChange: (ScanQuality) -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val options = listOf(
            ScanQuality.FAST to R.string.scan_quality_fast,
            ScanQuality.BALANCED to R.string.scan_quality_balanced,
            ScanQuality.ACCURATE to R.string.scan_quality_accurate,
        )
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            options.forEachIndexed { index, (option, label) ->
                SegmentedButton(
                    selected = option == quality,
                    onClick = { onChange(option) },
                    enabled = enabled,
                    shape = SegmentedButtonDefaults.itemShape(index, options.size)
                ) {
                    // Shrinks rather than clipping a long label (e.g. a selected one with its check mark).
                    Text(
                        stringResource(label),
                        maxLines = 1,
                        autoSize = TextAutoSize.StepBased(minFontSize = 10.sp, maxFontSize = 14.sp)
                    )
                }
            }
        }
        Text(
            text = stringResource(
                if (enabled) R.string.scan_quality_hint else R.string.scan_quality_unavailable
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

/** Content Uri the system camera can write the captured photo to, via the app's FileProvider. */
private fun fileProviderUri(context: android.content.Context, file: File): Uri =
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

/** Copy a picked gallery image into the app cache and return its path (the solver needs a file path). */
private suspend fun copyUriToCache(context: android.content.Context, uri: Uri): String? =
    withContext(Dispatchers.IO) {
        try {
            val input = context.contentResolver.openInputStream(uri)
            if (input == null) {
                null
            } else {
                val file = File(context.cacheDir, "scan_${System.currentTimeMillis()}.jpg")
                try {
                    input.use { source -> file.outputStream().use { output -> source.copyTo(output) } }
                } catch (e: Exception) {
                    file.delete() // don't leave a partial copy in the cache
                    throw e
                }
                file.absolutePath
            }
        } catch (e: Exception) {
            null
        }
    }

/** Renders [text] as markdown with LaTeX math (`$…$` inline and `$$…$$` block) via Markwon + jlatexmath. */
@Composable
internal fun MarkdownLatexText(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    textSizeSp: Float = 16f
) {
    val context = LocalContext.current
    val argb = color.toArgb()
    val textSizePx = with(LocalDensity.current) { textSizeSp.sp.toPx() }
    val markwon = remember(textSizePx) {
        Markwon.builder(context)
            .usePlugin(MarkwonInlineParserPlugin.create())
            .usePlugin(JLatexMathPlugin.create(textSizePx) { it.inlinesEnabled(true) })
            .build()
    }
    AndroidView(
        modifier = modifier,
        factory = { ctx -> TextView(ctx).apply { textSize = textSizeSp } },
        update = { tv ->
            tv.setTextColor(argb)
            markwon.setMarkdown(tv, normalizeLatex(text))
        }
    )
}

/** Normalize \(..\) and \[..\] delimiters to $..$ / $$..$$ so Markwon's latex ext renders them. */
// Markwon's jlatexmath only treats $$..$$ as math (single $..$ stays plain text),
// but with inlinesEnabled a $$..$$ span renders inline. So normalize every math
// delimiter the model might emit — \(..\), \[..\] and single $..$ — to $$..$$.
private const val DD = "$$"
private val parenMathRegex = Regex("""\\\((.+?)\\\)""", RegexOption.DOT_MATCHES_ALL)
private val bracketMathRegex = Regex("""\\\[(.+?)\\\]""", RegexOption.DOT_MATCHES_ALL)
// A single $..$ pair not adjacent to another $ (so it skips existing $$..$$ spans).
private val singleDollarRegex = Regex("(?<![$])[$](?![$])(.+?)(?<![$])[$](?![$])", RegexOption.DOT_MATCHES_ALL)

private fun normalizeLatex(s: String): String {
    var r = parenMathRegex.replace(s) { DD + it.groupValues[1] + DD }
    r = bracketMathRegex.replace(r) { DD + it.groupValues[1] + DD }
    r = singleDollarRegex.replace(r) { DD + it.groupValues[1] + DD }
    return r
}

@Composable
internal fun SuccessContent(
    answer: String,
    rawResponse: String,
    elapsedMs: Long,
    onUse: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    /** Shown under the answer: questions about it ([FollowUpSection]). */
    extra: @Composable () -> Unit = {}
) {
    val scroll = rememberScrollState()
    val follower = rememberEndFollower(scroll)
    AiStateScaffold(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .padding(horizontal = 24.dp)
                .padding(top = 8.dp, bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            AiHero(
                title = stringResource(R.string.answer_found),
                icon = Icons.Default.CheckCircle
            )
            // The model's full answer (markdown + LaTeX). Shares the "answer-card" bounds with
            // the Processing card, so the streaming text morphs into this result.
            AiCard(modifier = Modifier.fillMaxWidth().aiSharedBounds("answer-card"), colors = answerCardColors()) {
                MarkdownLatexText(
                    text = rawResponse.trim(),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                )
            }
            Text(
                text = stringResource(R.string.recognized_in, formatElapsed(elapsedMs)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onRetry) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.retry))
                }
                Button(onClick = onUse) {
                    Text(
                        text = if (answer.isNotBlank())
                            stringResource(R.string.use_answer, numberSeparators().withDecimalSign(answer))
                        else stringResource(R.string.use_expression)
                    )
                }
            }
            CompositionLocalProvider(LocalEndFollower provides follower) { extra() }
        }
    }
}

@Composable
internal fun ErrorContent(
    message: String,
    rawResponse: String?,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    /**
     * The model finished but didn't end with a single number to use. Its working usually holds
     * the result (e.g. a fraction like 5/4), so lead with "check the answer below" rather than
     * "Recognition failed".
     */
    checkOutput: Boolean = false,
    /** Shown at the end: questions about the output ([FollowUpSection]). */
    extra: @Composable () -> Unit = {},
) {
    // The model's output starts open, and the screen starts scrolled to its end, where the
    // result is; it can still be collapsed.
    var showRaw by remember { mutableStateOf(!rawResponse.isNullOrBlank()) }
    val scroll = rememberScrollState()
    val follower = rememberEndFollower(scroll)
    LaunchedEffect(showRaw) {
        if (!showRaw) return@LaunchedEffect
        // The rendered math lays out after the first frame (and the card expands), so follow the
        // content height as it grows instead of scrolling once; but not while the user is
        // reading further up (a follow-up reply streaming below would pull them down).
        snapshotFlow { scroll.maxValue }.collect { if (follower.following) scroll.scrollTo(it) }
    }

    AiStateScaffold(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .padding(horizontal = 24.dp)
                .padding(top = 8.dp, bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (checkOutput) {
                AiHero(
                    title = stringResource(R.string.check_output_title),
                    subtitle = stringResource(R.string.check_output_hint),
                    icon = Icons.Default.Info
                )
            } else {
                AiHero(
                    title = stringResource(R.string.recognition_error),
                    subtitle = message,
                    icon = Icons.Default.ErrorOutline,
                    error = true,
                    errorTitle = true
                )
            }
            if (!rawResponse.isNullOrBlank()) {
                TextButton(onClick = { showRaw = !showRaw }) {
                    Text(text = stringResource(R.string.raw_model_output))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Icon(
                        imageVector = if (showRaw) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(ButtonDefaults.IconSize)
                    )
                }
                AnimatedVisibility(visible = showRaw) {
                    // Rendered like the answer screen (markdown + LaTeX), so fractions and roots
                    // in the working read as math.
                    AiCard(modifier = Modifier.fillMaxWidth().testTag("model-output")) {
                        MarkdownLatexText(
                            text = rawResponse.trim(),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp)
                        )
                    }
                }
            }
            OutlinedButton(onClick = onRetry) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.retry))
            }
            CompositionLocalProvider(LocalEndFollower provides follower) { extra() }
        }
    }
}
/**
 * The model's file is gone (deleted outside the app) or can't be loaded (damaged). Offers to
 * download it again; for a damaged file also to retry, since a load can fail for a passing
 * reason such as low memory.
 */
@Composable
internal fun ModelUnusableContent(
    model: AiModel,
    missing: Boolean,
    detail: String,
    onRedownload: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit
) {
    AiStateScaffold(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .verticalScroll(rememberScrollState())
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            AiHero(
                title = stringResource(
                    if (missing) R.string.model_missing_title else R.string.model_unusable_title
                ),
                subtitle = stringResource(
                    if (missing) R.string.model_missing_description else R.string.model_unusable_description,
                    model.displayName, model.totalSizeDisplay
                ),
                icon = Icons.Default.ErrorOutline,
                error = true
            )
            if (detail.isNotBlank()) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!missing) {
                    OutlinedButton(onClick = onRetry) {
                        Text(stringResource(R.string.retry))
                    }
                }
                Button(onClick = onRedownload) {
                    Text(stringResource(R.string.download_again))
                }
            }
        }
    }
}

/**
 * The AI settings page (the menu's gear): which model to use, and the speed for pictures. Also
 * where the window sends the user when no usable model is downloaded yet.
 */
@Composable
private fun ModelSelectionContent(
    selectedModel: AiModel,
    downloadedModels: List<AiModel>,
    deviceRamGb: Int,
    scanQuality: ScanQuality,
    onScanQualityChange: (ScanQuality) -> Unit,
    onSelectModel: (AiModel) -> Unit,
    onDownloadModel: (AiModel) -> Unit,
    onDismiss: () -> Unit,
    showAiButton: Boolean = true,
    onShowAiButtonChange: (Boolean) -> Unit = {},
    /** Offer "Answer language" (only when the app isn't in English). */
    answerLanguageChoice: Boolean = false,
    answerInAppLanguage: Boolean = false,
    appLanguageName: String = "",
    translationDownloadSize: Long? = null,
    translationStatus: ScanViewModel.TranslationStatus? = null,
    onAnswerInAppLanguageChange: (Boolean) -> Unit = {},
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())

    // Two top-level groups: the Gemma 4 models (no account needed) and the gated models
    // that need a HuggingFace login. Today these coincide exactly with the requiresAuth split.
    val gemma4Models = AiModel.entries.filter { !it.requiresAuth }
    val loginModels = AiModel.entries.filter { it.requiresAuth }
    val recommended = AiModel.recommendedFor(deviceRamGb)

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            LargeTopAppBar(
                title = { Text(stringResource(R.string.ai_settings)) },
                navigationIcon = {
                    CloseButton(onDismiss = onDismiss, modifier = Modifier.aiSharedElement("close"))
                },
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.largeTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer
                )
            )
        }
    ) { innerPadding ->
        val listState = rememberLazyListState()
        LazyColumn(
            state = listState,
            // The scroll bar shows there's more than fits (the model list runs below the fold).
            modifier = Modifier.fillMaxSize().lazyListScrollbar(
                listState,
                topInset = innerPadding.calculateTopPadding() + 8.dp,
                bottomInset = innerPadding.calculateBottomPadding() + 8.dp
            ),
            // Fold the Scaffold insets into contentPadding (rather than Modifier.padding) so the
            // list fills the screen and items scroll behind the translucent nav bar, while the
            // first/last items stay clear of the app bar and system bars (incl. landscape cutouts).
            contentPadding = PaddingValues(
                start = 16.dp + innerPadding.calculateStartPadding(LocalLayoutDirection.current),
                end = 16.dp + innerPadding.calculateEndPadding(LocalLayoutDirection.current),
                top = innerPadding.calculateTopPadding(),
                bottom = 24.dp + innerPadding.calculateBottomPadding()
            )
        ) {
            // Material 3 Expressive settings: each section is a heading over a group of
            // connected tiles (rounded at the group's ends, a hairline gap between them).
            item { SettingsSectionHeader(stringResource(R.string.ai_settings_model)) }
            item {
                Text(
                    text = stringResource(R.string.choose_model_description, deviceRamGb),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp)
                )
            }
            listOf(
                R.string.models_group_gemma4 to gemma4Models,
                R.string.models_group_login to loginModels
            ).filter { it.second.isNotEmpty() }.forEach { (groupName, models) ->
                item(key = groupName) {
                    ModelGroupHeader(stringResource(groupName))
                    SettingsGroup {
                        models.forEachIndexed { index, model ->
                            ModelCard(model, model in downloadedModels, model == selectedModel,
                                model.minRamGb > deviceRamGb, deviceRamGb, onSelectModel, onDownloadModel,
                                isRecommended = model == recommended, index = index, count = models.size)
                        }
                    }
                }
            }
            // Below the fold on most phones; the scroll bar shows the page goes on.
            item { SettingsSectionHeader(stringResource(R.string.ai_settings_speed)) }
            item {
                // Disabled rather than hidden for models without it, so it doesn't seem to vanish.
                ScanQualitySwitch(
                    quality = scanQuality,
                    onChange = onScanQualityChange,
                    enabled = selectedModel.supportsScanQuality
                )
            }
            if (answerLanguageChoice) {
                item { SettingsSectionHeader(stringResource(R.string.ai_settings_answer_language)) }
                item {
                    AnswerLanguageSetting(
                        answerInAppLanguage, appLanguageName, onAnswerInAppLanguageChange,
                        downloadSize = translationDownloadSize, status = translationStatus,
                        grouped = true
                    )
                }
            }
            item { SettingsSectionHeader(stringResource(R.string.ai_settings_button)) }
            item { AiButtonSetting(showAiButton, onShowAiButtonChange) }
        }
    }
}

/**
 * A group of connected settings tiles, a hairline gap apart. Its tiles are choices (models,
 * answer language), so it's a selectable group: TalkBack reads them as radio buttons, "1 of 2".
 */
@Composable
private fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        content = content
    )
}

/**
 * The tiles' colours: a tonal container on the page's surface; the selected one in secondary. A
 * disabled tile (a model too large for the phone) keeps the container, so the group stays whole;
 * only its text greys out.
 */
@Composable
private fun settingsTileColors(): ListItemColors = ListItemDefaults.segmentedColors(
    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer
)

/**
 * "Answer language": English (the default, where the on-device model works best) or the app's
 * own language ([appLanguageName], as its speakers write it), translated on the phone. Shows the
 * translation's one-time [downloadSize] (null once it's on the phone) and its download [status].
 * Applies from the next answer.
 */
@Composable
internal fun AnswerLanguageSetting(
    inAppLanguage: Boolean,
    appLanguageName: String,
    onChange: (Boolean) -> Unit,
    downloadSize: Long? = null,
    status: ScanViewModel.TranslationStatus? = null,
    /** As a group of settings tiles (the settings page); plain radio rows in a dialog. */
    grouped: Boolean = false,
) {
    val context = LocalContext.current
    val appLanguageExtra: @Composable ColumnScope.() -> Unit = {
        when {
            status is ScanViewModel.TranslationStatus.Downloading -> {
                val fraction = if (status.total > 0) status.downloaded.toFloat() / status.total else 0f
                LinearWavyProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                )
                Text(
                    stringResource(R.string.ai_translation_downloading, (fraction * 100).toInt()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            status == ScanViewModel.TranslationStatus.Failed -> Text(
                stringResource(R.string.ai_translation_failed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 2.dp)
            )
            downloadSize != null -> Text(
                stringResource(R.string.ai_translation_size, Formatter.formatShortFileSize(context, downloadSize)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
    val options = listOf(
        Triple(!inAppLanguage, stringResource(R.string.ai_answer_english), stringResource(R.string.ai_answer_english_hint)),
        Triple(inAppLanguage, appLanguageName, stringResource(R.string.ai_answer_app_hint)),
    )
    if (grouped) {
        SettingsGroup {
            options.forEachIndexed { index, (selected, title, hint) ->
                SegmentedListItem(
                    selected = selected,
                    onClick = { onChange(index == 1) },
                    shapes = ListItemDefaults.segmentedShapes(index, options.size),
                    colors = settingsTileColors(),
                    leadingContent = { RadioButton(selected = selected, onClick = null) },
                    supportingContent = {
                        Column {
                            Text(hint)
                            if (index == 1) appLanguageExtra()
                        }
                    }
                ) { Text(title) }
            }
        }
    } else {
        Column(Modifier.selectableGroup()) {
            options.forEachIndexed { index, (selected, title, hint) ->
                AnswerLanguageOption(
                    selected = selected,
                    title = title,
                    hint = hint,
                    onClick = { onChange(index == 1) },
                    extra = if (index == 1) appLanguageExtra else ({})
                )
            }
        }
    }
}

@Composable
private fun AnswerLanguageOption(
    selected: Boolean,
    title: String,
    hint: String,
    onClick: () -> Unit,
    extra: @Composable ColumnScope.() -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            extra()
        }
    }
}

/**
 * "Show AI button": off makes the calculator plain again (the AI button goes away). It comes
 * back from here, or with 7 quick taps on AC.
 */
@Composable
internal fun AiButtonSetting(show: Boolean, onChange: (Boolean) -> Unit) {
    SegmentedListItem(
        checked = show,
        onCheckedChange = onChange,
        shapes = ListItemDefaults.segmentedShapes(0, 1),
        // A switch row keeps its colour either way: the switch itself shows the state.
        colors = ListItemDefaults.segmentedColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            selectedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ),
        supportingContent = { Text(stringResource(R.string.ai_settings_show_button_hint)) },
        trailingContent = { Switch(checked = show, onCheckedChange = null) }
    ) {
        Text(stringResource(R.string.ai_settings_show_button))
    }
}

/** A settings section's heading: Material 3's list subheader, title-small in the primary colour. */
@Composable
private fun SettingsSectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp)
    )
}

/** A group of models within the Model section ("Gemma 4", "Needs HuggingFace login"). */
@Composable
private fun ModelGroupHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp)
    )
}

@Composable
internal fun ModelCard(
    model: AiModel,
    isDownloaded: Boolean,
    isSelected: Boolean,
    tooLarge: Boolean,
    deviceRamGb: Int,
    onSelectModel: (AiModel) -> Unit,
    onDownloadModel: (AiModel) -> Unit,
    /** Labelled "Recommended": the biggest current model this device can run. */
    isRecommended: Boolean = false,
    /** Its place in its group of tiles, for the group's rounded ends. */
    index: Int = 0,
    count: Int = 1,
) {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    // A haptic tick on press, like the calculator keys; the tile's shape morphs on its own.
    LaunchedEffect(isPressed) {
        if (isPressed) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    SegmentedListItem(
        selected = isSelected,
        onClick = {
            when {
                isDownloaded -> onSelectModel(model)
                tooLarge -> Unit  // can't run on this device — the tile shows why
                else -> onDownloadModel(model)
            }
        },
        // A model this device can't run is disabled: its name greys out (the red line says
        // why), and a tap gives no ripple or haptic for an action that does nothing.
        enabled = isDownloaded || !tooLarge,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        colors = settingsTileColors(),
        interactionSource = interactionSource,
        modifier = Modifier.fillMaxWidth(),
        supportingContent = {
            Column {
                Text(stringResource(model.descriptionRes))
                Text(
                    // Downloaded: say so. Not yet: the download size, plus the RAM it needs
                    // unless the red line below already says that.
                    text = when {
                        isDownloaded -> stringResource(R.string.model_size_downloaded, model.totalSizeDisplay)
                        tooLarge -> stringResource(R.string.model_size_download, model.totalSizeDisplay)
                        else -> stringResource(
                            R.string.model_size_download_ram, model.totalSizeDisplay, model.minRamGb
                        )
                    }
                )
                if (tooLarge) {
                    Text(
                        text = stringResource(R.string.model_too_large, model.minRamGb, deviceRamGb),
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        },
        trailingContent = {
            if (isDownloaded) {
                Icon(
                    imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Outlined.CheckCircle,
                    contentDescription = stringResource(R.string.downloaded),
                    tint = if (isSelected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.CloudDownload,
                    contentDescription = stringResource(R.string.download_model),
                    tint = if (tooLarge) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = model.displayName, fontWeight = FontWeight.Medium)
            if (isRecommended) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary) {
                    Text(
                        text = stringResource(R.string.model_recommended),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun MobileDataWarningContent(
    model: AiModel,
    onContinue: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit
) {
    AiStateScaffold(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .verticalScroll(rememberScrollState())
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            AiHero(
                title = stringResource(R.string.mobile_data_title),
                subtitle = stringResource(R.string.mobile_data_description, model.totalSizeDisplay),
                icon = Icons.Default.ErrorOutline,
                error = true
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onCancel) {
                    Text(stringResource(R.string.cancel))
                }
                Button(onClick = onContinue) {
                    Text(stringResource(R.string.download_anyway))
                }
            }
        }
    }
}

@Composable
private fun FirstTimeWarningContent(
    onContinue: () -> Unit,
    onDismiss: () -> Unit
) {
    AiStateScaffold(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .verticalScroll(rememberScrollState())
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            AiHero(
                title = stringResource(R.string.ai_feature_title),
                subtitle = stringResource(R.string.ai_feature_description),
                icon = Icons.Default.Psychology
            )
            Button(onClick = onContinue) {
                Text(stringResource(R.string.ai_feature_continue))
            }
        }
    }
}

@Composable
private fun AuthErrorContent(
    httpCode: Int,
    model: AiModel,
    onRetry: () -> Unit,
    onReauth: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current

    AiStateScaffold(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .verticalScroll(rememberScrollState())
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            if (httpCode == 403) {
                AiHero(
                    title = stringResource(R.string.license_required_title),
                    subtitle = stringResource(R.string.license_required_description, model.displayName),
                    icon = Icons.Default.ErrorOutline,
                    error = true
                )
                Button(onClick = {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(model.licenseUrl)))
                }) {
                    Text(stringResource(R.string.accept_license))
                }
            } else {
                AiHero(
                    title = stringResource(R.string.token_invalid_title),
                    subtitle = stringResource(R.string.token_invalid_description),
                    icon = Icons.Default.ErrorOutline,
                    error = true
                )
                Button(onClick = onReauth) {
                    Text(stringResource(R.string.sign_in_again))
                }
            }

            OutlinedButton(onClick = onRetry) {
                Text(stringResource(R.string.retry))
            }
        }
    }
}

@Composable
private fun SignInContent(
    model: AiModel,
    onSignIn: () -> Unit,
    onDismiss: () -> Unit
) {
    AiStateScaffold(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .verticalScroll(rememberScrollState())
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            AiHero(
                title = stringResource(R.string.hf_token_title),
                subtitle = stringResource(R.string.hf_token_description, model.displayName),
                icon = Icons.AutoMirrored.Filled.Login
            )
            Button(onClick = onSignIn) {
                Text(stringResource(R.string.sign_in_huggingface))
            }
        }
    }
}

@Composable
internal fun DownloadingContent(
    currentFile: String,
    downloadedBytes: Long,
    totalBytes: Long,
    fileIndex: Int,
    fileCount: Int,
    onCancel: () -> Unit,
    onDismiss: () -> Unit
) {
    AiStateScaffold(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .verticalScroll(rememberScrollState())
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            AiHero(
                title = stringResource(R.string.downloading_model),
                icon = Icons.Default.CloudDownload,
                pulsing = true
            )
            Text(
                text = stringResource(R.string.download_file_progress, fileIndex + 1, fileCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = currentFile,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            val progress = if (totalBytes > 0) downloadedBytes.toFloat() / totalBytes.toFloat() else null
            AiDownloadBar(
                progress = progress,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            )
            Text(
                text = when {
                    progress != null ->
                        "${formatBytes(downloadedBytes)} / ${formatBytes(totalBytes)} (${(progress * 100).toInt()}%)"
                    downloadedBytes > 0 -> formatBytes(downloadedBytes)
                    else -> ""
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.animateContentSize()
            )
            Text(
                text = stringResource(R.string.download_warning),
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(onClick = onCancel) {
                Text(stringResource(R.string.cancel))
            }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    return when {
        bytes >= 1_073_741_824 -> "%.1f GB".format(bytes / 1_073_741_824.0)
        bytes >= 1_048_576 -> "%.1f MB".format(bytes / 1_048_576.0)
        bytes >= 1_024 -> "%.0f KB".format(bytes / 1_024.0)
        else -> "$bytes B"
    }
}

internal fun formatElapsed(ms: Long): String {
    val seconds = ms / 1000
    return when {
        seconds < 60 -> "${seconds}s"
        else -> "${seconds / 60}m ${seconds % 60}s"
    }
}
