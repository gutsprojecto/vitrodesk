package de.feldlicht.vitrodesk.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toIntSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.runtime.remember
import de.feldlicht.vitrodesk.R

/** Soft pools of light behind everything, so glass has something to let through. */
@Composable
fun Backdrop(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
  val look = look
  Box(
    modifier.fillMaxSize().background(look.content).drawBehind {
      if (look.plain) return@drawBehind
      val strength = if (look.dark) 1f else .6f
      pool(look.poolA, .30f * strength, .10f, .12f, .45f)
      pool(look.poolB, .26f * strength, .90f, .18f, .42f)
      pool(look.accent, .36f * strength, .60f, 1f, .50f)
    },
    content = content,
  )
}

private fun DrawScope.pool(color: Color, alpha: Float, x: Float, y: Float, reach: Float) = drawRect(
  Brush.radialGradient(
    listOf(color.copy(alpha = alpha), color.copy(alpha = 0f)),
    center = Offset(size.width * x, size.height * y),
    radius = maxOf(size.width, size.height) * reach,
  ),
)

/**
 * Frosted glass: the colors behind come through, a fine grain lies on it, and the edge is the same
 * all around. Nothing is blurred: behind it are only soft gradients.
 */
@Composable
fun Modifier.glass(radius: Dp, floating: Boolean = false): Modifier {
  val look = look
  val shape = RoundedCornerShape(radius)
  val grain = ImageBitmap.imageResource(R.drawable.grain)
  val noise = remember(grain) { ShaderBrush(ImageShader(grain, TileMode.Repeated, TileMode.Repeated)) }
  val fill = when {
    look.plain -> look.frame
    look.dark -> look.fg.copy(alpha = if (floating) .12f else .07f)
    else -> Color.White.copy(alpha = if (floating) .72f else .58f)
  }
  val edge = if (look.plain) look.line else if (look.dark) look.fg.copy(alpha = .16f) else look.fg.copy(alpha = .10f)
  return this
    .clip(shape)
    .background(fill)
    .then(if (floating && !look.plain) Modifier.drawBehind { drawRect(noise, alpha = if (look.dark) .25f else .16f) } else Modifier)
    .border(Size.line, edge, shape)
}

/** The picture of everything behind the windows. Only drawn into while one is there. */
class Behind { internal var layer by mutableStateOf<GraphicsLayer?>(null) }

/** Android can blur since version 12. */
private val BLURS = Build.VERSION.SDK_INT >= 31

/** Put on what lies behind the windows: lets them see it. */
@Composable
fun Modifier.seenThrough(layer: Layer): Modifier {
  if (!BLURS) return this
  val picture = rememberGraphicsLayer()
  return drawWithContent {
    if (layer.seen) {
      picture.record { this@drawWithContent.drawContent() }
      layer.behind.layer = picture
      drawLayer(picture)
    } else drawContent()
  }
}

/** Frosted glass over anything: what is behind shows through, too soft to disturb the words on it. */
@Composable
fun Modifier.frosted(radius: Dp, behind: Behind): Modifier {
  val look = look
  if (look.plain || !BLURS) return panel(radius, solid = look.plain)
  val shape = RoundedCornerShape(radius)
  val blurred = rememberGraphicsLayer()
  var place by remember { mutableStateOf<LayoutCoordinates?>(null) }
  val grain = ImageBitmap.imageResource(R.drawable.grain)
  val noise = remember(grain) { ShaderBrush(ImageShader(grain, TileMode.Repeated, TileMode.Repeated)) }
  return this
    .onPlaced { place = it }
    .clip(shape)
    .background(look.frame)
    .drawBehind {
      val picture = behind.layer
      val at = place?.takeIf { it.isAttached }
      if (picture != null && at != null) {
        val from = at.findRootCoordinates().localPositionOf(at, Offset.Zero)
        blurred.renderEffect = BLUR.dp.toPx().let { BlurEffect(it, it, TileMode.Clamp) }
        blurred.record(size = size.toIntSize()) { translate(-from.x, -from.y) { drawLayer(picture) } }
        drawLayer(blurred)
      }
      drawRect(look.frame, alpha = if (look.dark) .72f else .82f)
      drawRect(noise, alpha = if (look.dark) .2f else .12f)
    }
    .border(Size.line, look.fg.copy(alpha = .16f), shape)
}

private const val BLUR = 18

/** Glass over the terminal: nearly solid, or text would shine through. */
@Composable
fun Modifier.panel(radius: Dp, solid: Boolean = false): Modifier {
  val look = look
  val shape = RoundedCornerShape(radius)
  return clip(shape).background(look.frame.copy(alpha = if (solid) 1f else .97f)).border(Size.line, look.fg.copy(alpha = if (look.plain) 1f else .14f), shape)
}
