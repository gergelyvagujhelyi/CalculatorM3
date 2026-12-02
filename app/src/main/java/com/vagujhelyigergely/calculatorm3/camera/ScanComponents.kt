@file:OptIn(
    ExperimentalSharedTransitionApi::class,
    ExperimentalMaterial3ExpressiveApi::class,
    ExperimentalMaterial3Api::class
)

package com.vagujhelyigergely.calculatorm3.camera

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.EaseInOutSine
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import kotlinx.coroutines.delay
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.vagujhelyigergely.calculatorm3.R

// ---------------------------------------------------------------------------
// Shared-element plumbing
//
// The scan UI is a state machine, not a NavHost, so there's no automatic shared
// element scope. We expose the SharedTransitionScope (from the SharedTransitionLayout
// that wraps the AnimatedContent in CameraScanScreen) and the per-content
// AnimatedVisibilityScope through CompositionLocals, so the building blocks below can
// opt elements into shared-bounds morphs without every state composable having to
// thread the two scopes through its signature.
//
// When the locals are absent (e.g. an @Preview that renders a single state with no
// SharedTransitionLayout around it) the shared modifiers degrade to no-ops, so the
// same composables stay previewable.
// ---------------------------------------------------------------------------

internal val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope?> { null }
internal val LocalAiVisibilityScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

/** Morphing shared bounds keyed by [key] — used for elements whose content changes between states. */
@Composable
internal fun Modifier.aiSharedBounds(key: String): Modifier {
    val shared = LocalSharedTransitionScope.current
    val visibility = LocalAiVisibilityScope.current
    return if (shared != null && visibility != null) {
        with(shared) { sharedBounds(rememberSharedContentState(key), visibility) }
    } else this
}

/** Shared element keyed by [key] — used for identical content that should stay anchored across states. */
@Composable
internal fun Modifier.aiSharedElement(key: String): Modifier {
    val shared = LocalSharedTransitionScope.current
    val visibility = LocalAiVisibilityScope.current
    return if (shared != null && visibility != null) {
        with(shared) { sharedElement(rememberSharedContentState(key), visibility) }
    } else this
}

// ---------------------------------------------------------------------------
// Layout scaffolding shared by every scan state
// ---------------------------------------------------------------------------

/** The close (X) button anchored top-start on every scan screen. */
@Composable
internal fun CloseButton(onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onDismiss, modifier = modifier) {
        Icon(
            imageVector = Icons.Default.Close,
            contentDescription = stringResource(R.string.close),
            tint = MaterialTheme.colorScheme.onSurface
        )
    }
}

/**
 * Common full-screen container for every AI screen: a Material 3 full-screen-dialog layout, i.e. a
 * top app bar with the close (X) as its navigation icon and an optional [title], over a [content]
 * slot (BoxScope, so callers can centre their column) that sits below the bar and above the
 * navigation bar. The bar takes on a tint once the content scrolls under it.
 */
@Composable
internal fun AiStateScaffold(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    showClose: Boolean = true,
    /** The screen's name in the app bar; null for screens whose hero already says it. */
    title: String? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            if (showClose) {
                TopAppBar(
                    title = {
                        if (title != null) Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    navigationIcon = {
                        CloseButton(onDismiss = onDismiss, modifier = Modifier.aiSharedElement("close"))
                    },
                    scrollBehavior = scrollBehavior,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer
                    )
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
            content = content
        )
    }
}

/**
 * Centered hero header used by most states: a morphing icon-or-loader slot (shared
 * bounds keyed "hero-icon") above a shared title and an optional hint. The icon sits on an
 * expressive shape (the AI menu's tiles use the same family), tonal for normal states and the
 * error container for errors ([error]). Because the slot and title keep stable keys across
 * states, switching states animates the hero smoothly instead of cutting.
 */
@Composable
internal fun AiHero(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    subtitle: String? = null,
    loading: Boolean = false,
    pulsing: Boolean = false,
    /** An error or warning state: the icon on the error container. */
    error: Boolean = false,
    /** A failure (not just a warning): the title in the error colour too. */
    errorTitle: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Box(
            modifier = Modifier.aiSharedBounds("hero-icon"),
            contentAlignment = Alignment.Center
        ) {
            when {
                loading -> AiLoader()
                icon != null -> {
                    val pulse = if (pulsing) rememberPulseScale() else 1f
                    Box(
                        modifier = Modifier
                            .size(HERO_SIZE)
                            .graphicsLayer { scaleX = pulse; scaleY = pulse }
                            .background(
                                if (error) colors.errorContainer else colors.primaryContainer,
                                MaterialShapes.Cookie9Sided.toShape()
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (error) colors.onErrorContainer else colors.onPrimaryContainer,
                            modifier = Modifier.size(40.dp)
                        )
                    }
                }
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            color = if (errorTitle) colors.error else Color.Unspecified,
            modifier = Modifier.aiSharedBounds("hero-title")
        )
        if (subtitle != null) AiHint(subtitle)
    }
}

/** The hero's icon shape and loader, the same size so one morphs into the other. */
private val HERO_SIZE = 88.dp

/** Standard centered secondary text; animates its size so phase/text swaps grow smoothly. */
@Composable
internal fun AiHint(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = modifier
    )
}

/**
 * The app's card: a filled, tonal container (Material 3 separates surfaces by tone, not shadow)
 * with the large corner shape. [colors] lets the answer use its own, stronger container.
 */
@Composable
internal fun AiCard(
    modifier: Modifier = Modifier,
    colors: CardColors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
    ),
    content: @Composable () -> Unit
) {
    Card(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        colors = colors
    ) {
        content()
    }
}

/** The colours of the card holding an answer: the primary container, so the result stands out. */
@Composable
internal fun answerCardColors(): CardColors = CardDefaults.cardColors(
    containerColor = MaterialTheme.colorScheme.primaryContainer,
    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
)

/**
 * A section heading on an AI page ("Problem", "Steps", "Ask about this answer"): Material 3's
 * list-subheader style, title-small in the primary colour.
 */
@Composable
internal fun AiSectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
    )
}

/**
 * An empty list ("No history yet"): an icon on a soft expressive shape above the message,
 * centred, so the space reads as intentionally empty rather than broken.
 */
@Composable
internal fun AiEmptyState(icon: ImageVector, text: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialShapes.Cookie9Sided.toShape()),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(32.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

// ---------------------------------------------------------------------------
// Loaders
// ---------------------------------------------------------------------------

/**
 * The M3-Expressive morphing loading indicator in its tonal container, sized like the hero's
 * icon shape so the two morph into each other.
 */
@Composable
internal fun AiLoader(modifier: Modifier = Modifier) {
    ContainedLoadingIndicator(modifier = modifier.size(HERO_SIZE))
}

/**
 * Download progress bar. [progress] in 0..1 draws a determinate wavy bar (animated so
 * it eases toward each new value); null draws the indeterminate wavy bar (used while
 * waiting for the network before any bytes arrive).
 */
@Composable
internal fun AiDownloadBar(progress: Float?, modifier: Modifier = Modifier) {
    if (progress == null) {
        LinearWavyProgressIndicator(modifier = modifier)
    } else {
        val animated by animateFloatAsState(
            targetValue = progress.coerceIn(0f, 1f),
            animationSpec = tween(400),
            label = "downloadProgress"
        )
        LinearWavyProgressIndicator(progress = { animated }, modifier = modifier)
    }
}

// ---------------------------------------------------------------------------
// Shimmer skeletons (for first-paint loading, e.g. the model list)
// ---------------------------------------------------------------------------

/** A sweeping highlight gradient that animates across the element, clipped to [shape]. */
@Composable
internal fun Modifier.shimmer(shape: Shape = RoundedCornerShape(16.dp)): Modifier {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val x by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(animation = tween(1300, easing = LinearEasing)),
        label = "shimmerX"
    )
    val base = MaterialTheme.colorScheme.surfaceVariant
    val highlight = MaterialTheme.colorScheme.surfaceContainerHighest
    return this
        .clip(shape)
        .drawBehind {
            val w = size.width
            val offset = x * 2f * w - w
            drawRect(
                Brush.linearGradient(
                    colors = listOf(base, highlight, base),
                    start = Offset(offset, 0f),
                    end = Offset(offset + w, 0f)
                )
            )
        }
}

/**
 * A few shimmering placeholder lines, used as a skeleton "answer" while the vision
 * model prefills the image (the genuinely slow, token-less phase) — it then morphs
 * into the streaming text as tokens arrive.
 */
@Composable
internal fun ShimmerLines(modifier: Modifier = Modifier, lines: Int = 3) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        repeat(lines) { index ->
            val isLast = index == lines - 1
            Box(
                modifier = Modifier
                    .fillMaxWidth(if (isLast) 0.55f else 1f)
                    .height(14.dp)
                    .shimmer(RoundedCornerShape(7.dp))
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Small helpers
// ---------------------------------------------------------------------------

/** A gentle 1.0→1.12 breathing scale, for icons of in-progress states. */
@Composable
internal fun rememberPulseScale(): Float {
    val transition = rememberInfiniteTransition(label = "pulse")
    val scale by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = EaseInOutSine),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseScale"
    )
    return scale
}

/**
 * The standard Android scroll bar on a LazyColumn using [state]: a thin neutral thumb along the
 * end edge, no track. Like the platform's, it shows briefly when the page opens (so a page taller
 * than the screen says so) and while scrolling, then fades out. Compose has no built-in one, so
 * it's drawn from the list's exact [androidx.compose.foundation.ScrollIndicatorState].
 * [topInset]/[bottomInset] keep it clear of the app bar and navigation bar.
 */
@Composable
internal fun Modifier.lazyListScrollbar(
    state: androidx.compose.foundation.lazy.LazyListState,
    topInset: androidx.compose.ui.unit.Dp = 0.dp,
    bottomInset: androidx.compose.ui.unit.Dp = 0.dp,
): Modifier {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    // Shown on open, then whenever a scroll is in progress; fades after a short delay.
    var awake by remember { mutableStateOf(true) }
    LaunchedEffect(state.isScrollInProgress) {
        if (state.isScrollInProgress) {
            awake = true
        } else {
            delay(SCROLLBAR_FADE_DELAY_MS)
            awake = false
        }
    }
    val alpha by animateFloatAsState(
        targetValue = if (awake) 0.5f else 0f,
        animationSpec = tween(durationMillis = if (awake) 150 else 500),
        label = "scrollbarAlpha"
    )
    return drawWithContent {
        drawContent()
        val indicator = state.scrollIndicatorState ?: return@drawWithContent
        val content = indicator.contentSize.toFloat()
        val viewport = indicator.viewportSize.toFloat()
        if (alpha == 0f || content <= viewport) return@drawWithContent
        val trackTop = topInset.toPx()
        val track = size.height - trackTop - bottomInset.toPx()
        val thumb = (track * viewport / content).coerceIn(24.dp.toPx(), track)
        val progress = (indicator.scrollOffset / (content - viewport)).coerceIn(0f, 1f)
        val width = 4.dp.toPx()
        val x = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) 2.dp.toPx()
            else size.width - width - 2.dp.toPx()
        drawRoundRect(
            color = color.copy(alpha = alpha),
            topLeft = Offset(x, trackTop + (track - thumb) * progress),
            size = androidx.compose.ui.geometry.Size(width, thumb),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(width / 2)
        )
    }
}

/** How long the scroll bar stays after opening or scrolling before it fades (as on Android). */
private const val SCROLLBAR_FADE_DELAY_MS = 1500L
