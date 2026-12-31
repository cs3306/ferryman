package app.freeferry.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer

/** 光从哪儿来：有球的页跟着球，别的页在左上角。每组是圆心 x、y 和半径 x、y，都按屏幕宽高的比例。 */
enum class Scene(internal val near: FloatArray, internal val far: FloatArray, internal val halo: Color?) {
    Wide(floatArrayOf(.24f, .39f, .44f, .7f), floatArrayOf(.18f, .23f, .73f, 1.14f), null),
    Phone(floatArrayOf(.5f, .25f, .79f, .43f), floatArrayOf(.18f, .15f, 1.38f, .92f), null),
    Page(floatArrayOf(.14f, 0f, .99f, .55f), floatArrayOf(.14f, .09f, 1.44f, 1.07f), Color(0x5239856A)),
    Desk(floatArrayOf(.375f, .44f, .43f, .73f), floatArrayOf(.22f, .21f, .76f, 1.12f), null),
    TvPage(floatArrayOf(.16f, .01f, .53f, .86f), floatArrayOf(.2f, .2f, .82f, 1.1f), Color(0x593A8368)),
}

/** 整屏底色。画好存成一层，之后每帧只贴，电视盒子才跟得上。 */
fun Modifier.backdrop(shift: () -> Shift, scene: Scene) = drawWithCache {
    val made = HashMap<Mood, GraphicsLayer>()
    fun layer(mood: Mood) = made.getOrPut(mood) {
        obtainGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen; record { paint(mood, scene) } }
    }
    onDrawBehind {
        val now = shift()
        if (now.t < 1f) drawLayer(layer(now.from).apply { alpha = 1f })
        drawLayer(layer(now.to).apply { alpha = now.t })
    }
}

private fun DrawScope.paint(mood: Mood, scene: Scene) {
    drawRect(mood.edge)
    fun glow(at: FloatArray, vararg stops: Pair<Float, Color>) = withTransform({
        translate(at[0] * size.width, at[1] * size.height); scale(at[2] * size.width, at[3] * size.height, Offset.Zero)
    }) { drawRect(Brush.radialGradient(*stops, center = Offset.Zero, radius = 1f), Offset(-9f, -9f), Size(18f, 18f)) }
    fun Color.clear() = copy(alpha = 0f)
    glow(scene.far, 0f to mood.mid, .08f to mood.mid, .62f to mood.low, .98f to mood.low.clear())
    val near = when {
        scene.halo == null -> mood.glow
        mood == Mood.On || mood == Mood.Wait -> scene.halo
        else -> mood.glow.copy(alpha = .45f)
    }
    glow(scene.near, 0f to near, .85f to near.clear())
}
