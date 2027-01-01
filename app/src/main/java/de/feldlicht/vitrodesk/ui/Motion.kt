package de.feldlicht.vitrodesk.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Everything that moves does so alike: quick to start, soft to stop. All of it is off when Android's animations are. */
object Motion {
  val curve = CubicBezierEasing(.2f, .8f, .2f, 1f)
  const val SHORT = 140
  const val NORMAL = 220
  fun <T> short() = tween<T>(SHORT, easing = curve)
  fun <T> normal() = tween<T>(NORMAL, easing = curve)
}

/** Comes in softly when it is first shown, from [from] at its side if there is one. */
@Composable
fun Modifier.appears(from: Dp? = null, small: Boolean = false): Modifier {
  val at = remember { Animatable(0f) }
  LaunchedEffect(Unit) { at.animateTo(1f, Motion.normal()) }
  return graphicsLayer {
    alpha = at.value
    if (from != null) translationX = from.toPx() * (1 - at.value)
    if (small) { scaleX = .6f + .4f * at.value; scaleY = scaleX }
  }
}

private class Glide(private val scope: CoroutineScope) {
  private val way = Animatable(1f)
  private var offset = 0f
  private var last = Float.NaN

  fun at(y: Float): Int {
    if (last.isNaN()) last = y
    if (y != last) {
      offset = offset * (1 - way.value) + last - y
      last = y
      scope.launch(start = CoroutineStart.UNDISPATCHED) { way.snapTo(0f); way.animateTo(1f, Motion.normal()) }
    }
    return (offset * (1 - way.value)).roundToInt()
  }
}

/** Slides to a new place in its column instead of jumping there. */
@Composable
fun Modifier.glides(): Modifier {
  val scope = rememberCoroutineScope()
  val glide = remember { Glide(scope) }
  return layout { measurable, constraints ->
    val placed = measurable.measure(constraints)
    layout(placed.width, placed.height) { placed.place(0, coordinates?.let { glide.at(it.positionInParent().y) } ?: 0) }
  }
}

/** Goes around and around, from 0 to 360. */
@Composable
fun rememberTurning(): () -> Float {
  val turning = rememberInfiniteTransition(label = "ring")
  val angle = turning.animateFloat(0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart), label = "ring")
  return { angle.value }
}
