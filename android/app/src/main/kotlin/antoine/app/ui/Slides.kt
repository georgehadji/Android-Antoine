package antoine.app.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset

/**
 * Shows [target], and moves when it changes. A deeper one ([depth]) slides in over the one it came from. Back takes
 * it out the same way, under the finger while the back gesture lasts. One as deep melts into the other, in place.
 *
 * [back]: where Back leads, or null when Back isn't this one's. Each [content] needs a background of its own.
 */
@Composable
internal fun <T : Any> Slides(
    target: T,
    depth: (T) -> Int,
    back: T?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    val state = remember { SeekableTransitionState(target) }
    // the first one has z 0 whatever its depth is, so the others count from there
    val ground = remember { depth(target) }
    val leave by rememberUpdatedState(onBack)
    var gesture by remember { mutableStateOf<Float?>(null) }
    PredictiveBackHandler(enabled = back != null) { events ->
        try {
            events.collect { gesture = it.progress }
            leave()
        } finally {
            gesture = null
        }
    }
    val pulled = gesture
    LaunchedEffect(target, back, pulled) {
        // the moves below are linear, so a pulled screen stays under the finger; let go, the spring takes over
        if (pulled != null && back != null) {
            state.seekTo(pulled, back)
        } else {
            state.animateTo(target, spring(dampingRatio = 1f, stiffness = 350f))
        }
    }
    rememberTransition(state, label = "slides").AnimatedContent(
        modifier = modifier,
        transitionSpec = {
            val by = depth(targetState) - depth(initialState)
            val z = (depth(targetState) - ground).toFloat()
            val move = tween<IntOffset>(300, easing = LinearEasing)
            val melt = tween<Float>(300, easing = LinearEasing)
            // the one underneath moves a quarter as far
            val (enter, exit) = when {
                by > 0 -> slideIntoContainer(SlideDirection.Start, move) to slideOutOfContainer(SlideDirection.Start, move) { it / 4 }
                by < 0 -> slideIntoContainer(SlideDirection.End, move) { it / 4 } to slideOutOfContainer(SlideDirection.End, move)
                else -> fadeIn(melt) to fadeOut(melt)
            }
            ContentTransform(enter, exit, z)
        },
    ) { content(it) }
}
