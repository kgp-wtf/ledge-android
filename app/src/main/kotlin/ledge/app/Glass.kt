package ledge.app

import android.graphics.RenderEffect as PlatformEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp

/** What lies behind the glass: drawn once for the screen, and again, blurred, inside each bar. */
@Stable
class Backdrop(val layer: GraphicsLayer) {
    var at by mutableStateOf(Offset.Zero)
}

@Composable
fun rememberBackdrop(): Backdrop {
    val layer = rememberGraphicsLayer()
    return remember(layer) { Backdrop(layer) }
}

private val blurs = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

fun Modifier.backdrop(backdrop: Backdrop) = if (!blurs) this else this
    .onGloballyPositioned { backdrop.at = it.positionInRoot() }
    .drawWithContent {
        backdrop.layer.record { this@drawWithContent.drawContent() }
        drawLayer(backdrop.layer)
    }

/** How the glass is drawn; which one depends on the Android version. */
enum class Glass { Solid, Blurred, Bent }

val glassHere: Glass = when {
    !blurs -> Glass.Solid
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && newLens() != null -> Glass.Bent
    else -> Glass.Blurred
}

/** The least tint over [Glass]: any less, and the text on it is hard to read over some pictures. */
fun tintOf(l: Look, glass: Glass) = l.glass.copy(alpha = if (glass == Glass.Solid) 0.97f else if (l.dark) 0.82f else 0.84f)

private val bevel = 14.dp

/**
 * Glass. [moving] is read while drawing, so that the glass is drawn again when
 * something behind it moves. From Android 13 it bends what is behind its edges,
 * Android 12 only blurs, and before that the tint is nearly solid. Without a
 * [shape] it is a bar along the top, with its edge below.
 */
fun Modifier.glass(backdrop: Backdrop, shape: RoundedCornerShape?, moving: () -> Unit) = composed {
    val l = look
    val tint = tintOf(l, glassHere)
    val layer = rememberGraphicsLayer()
    val lens = remember { if (glassHere == Glass.Bent && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) newLens()?.let(::Lens) else null }
    var at by remember { mutableStateOf(Offset.Zero) }
    this
        .onGloballyPositioned { at = it.positionInRoot() }
        .then(
            if (shape == null || lens == null) Modifier
            else Modifier.dropShadow(shape, Shadow(18.dp, Color.Black, offset = DpOffset(0.dp, 5.dp), alpha = if (l.dark) 0.34f else 0.13f)),
        )
        .clip(shape ?: RectangleShape)
        .drawBehind {
            drawRect(l.window)
            if (glassHere != Glass.Solid) {
                moving()
                val off = backdrop.at - at
                layer.renderEffect = if (lens != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    lens.effect(size, shape?.topStart?.toPx(size, this), density, tint, l.dark)
                } else {
                    BlurEffect(24.dp.toPx(), 24.dp.toPx(), TileMode.Clamp)
                }
                layer.record {
                    drawRect(l.window)
                    translate(off.x, off.y) { drawLayer(backdrop.layer) }
                }
                drawLayer(layer)
            }
            if (lens == null) drawRect(tint)
        }
        .then(
            when {
                lens != null -> Modifier // it draws its own edge
                shape != null -> Modifier.border(0.8.dp, l.edge, shape)
                else -> Modifier.drawWithContent {
                    drawContent()
                    val line = 0.8.dp.toPx()
                    drawRect(l.edge, Offset(0f, size.height - line), Size(size.width, line))
                }
            },
        )
}

/** Keeps one shader for a bar, and its effect for as long as nothing about the bar changes. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class Lens(private val shader: RuntimeShader) {
    private var made: List<Any?> = emptyList()
    private var effect: RenderEffect? = null

    fun effect(size: Size, radius: Float?, density: Float, tint: Color, dark: Boolean): RenderEffect? {
        val wanted = listOf(size, radius, density, tint, dark)
        if (wanted == made) return effect
        val s = shader
        s.setFloatUniform("size", size.width, size.height)
        s.setFloatUniform("radius", radius ?: -1f)
        s.setFloatUniform("dp", density)
        s.setFloatUniform("tint", tint.red, tint.green, tint.blue, tint.alpha)
        s.setFloatUniform("dark", if (dark) 1f else 0f)
        s.setFloatUniform("bevel", bevel.value * density)
        val blur = 12 * density
        effect = PlatformEffect.createChainEffect(
            PlatformEffect.createRuntimeShaderEffect(s, "behind"),
            PlatformEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP),
        ).asComposeRenderEffect()
        made = wanted
        return effect
    }
}

/** Null if this phone can't compile it. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun newLens(): RuntimeShader? = try {
    RuntimeShader(LENS)
} catch (_: RuntimeException) {
    null
}

/**
 * The glass of rust-glass by Mohammad Amara (github.com/MasterKPG/rust-glass),
 * MIT license, see assets/licenses/rust-glass.txt. Made smaller for Ledge.
 *
 * The surface is flat in the middle and curves down near its outline. There,
 * what is behind shows from further inside, red a little more than blue.
 * Looks behind once per pixel, and three times where it bends.
 */
internal const val LENS = """
uniform shader behind;  // already blurred
uniform float2 size;
uniform float radius;   // of the corners; below 0 for a bar with only a lower edge
uniform float dp;
uniform float4 tint;    // a is its strength
uniform float dark;
uniform float bevel;    // width of the curved part

// Distance to the outline, negative inside, and the direction out.
float3 outline(float2 p) {
    if (radius < 0.0) return float3(p.y - size.y, 0.0, 1.0);
    float2 mid = size * 0.5;
    float r = max(min(radius, min(mid.x, mid.y)), 0.001);
    float2 s = float2(p.x < mid.x ? -1.0 : 1.0, p.y < mid.y ? -1.0 : 1.0);
    float2 q = abs(p - mid) - (mid - r);
    if (q.x > 0.0 && q.y > 0.0) {
        float l = max(length(q), 0.0001);
        return float3(l - r, s * q / l);
    }
    return q.x > q.y ? float3(q.x - r, s.x, 0.0) : float3(q.y - r, 0.0, s.y);
}

float3 look(float2 p) {
    return behind.eval(clamp(p, float2(0.5), size - 0.5)).rgb;
}

float gauss(float x) { return exp(-x * x); }

half4 main(float2 p) {
    float3 o = outline(p);
    float depth = max(-o.x, 0.0);
    float2 n = o.yz;
    float curve = 0.0;
    float3 c;
    if (depth < bevel) {
        // A quarter circle: steep at the rim, flat where the bevel ends.
        float u = depth / bevel;
        curve = 1.0 - sqrt(max(1.0 - (1.0 - u) * (1.0 - u), 0.0));
        float2 shift = -n * curve * bevel * 1.7;
        c = float3(look(p + shift * 1.14).r, look(p + shift).g, look(p + shift * 0.86).b);
    } else {
        c = look(p);
    }
    // Livelier colours behind, then the tint that keeps text readable. The rim, where no text is, stays clearer.
    float grey = dot(c, float3(0.299, 0.587, 0.114));
    c = clamp(mix(float3(grey), c, 1.35), 0.0, 1.0);
    float clear = 1.0 - smoothstep(0.0, bevel * 0.55, depth);
    c = mix(c, tint.rgb, tint.a * (1.0 - 0.36 * clear));

    // Light from the top left: a bright line there, and a fainter one where it leaves.
    float facing = radius < 0.0 ? -0.45 : dot(n, float2(-0.45, -0.89));
    float light = 0.30 + 0.70 * pow(max(facing, 0.0), 1.6) + 0.35 * pow(max(-facing, 0.0), 1.2);
    float line = gauss((depth - 0.7 * dp) / (0.62 * dp));
    float soft = exp(-depth / (3.2 * dp));
    c = mix(c, float3(1.0), clamp(light * (line * mix(0.95, 0.42, dark) + soft * mix(0.35, 0.09, dark)), 0.0, 1.0));
    // A thin shade right at the outline, so that light glass ends somewhere.
    c = mix(c, float3(0.0), gauss(depth / (0.55 * dp)) * mix(0.20, 0.30, dark));

    // Less than one step of colour, against bands.
    c += (fract(52.9829189 * fract(dot(p, float2(0.06711056, 0.00583715)))) - 0.5) / 255.0;
    return half4(half3(clamp(c, 0.0, 1.0)), 1.0);
}
"""

/** The plain window colour with two soft neutral lights, as on Windows. */
@Composable
fun Modifier.glow(): Modifier {
    val l = look
    return background(l.window).drawBehind {
        val lights = listOf(Offset(size.width * 0.05f, 0f), Offset(size.width, size.height))
        for ((light, at) in l.glow zip lights) {
            drawRect(Brush.radialGradient(listOf(light, Color.Transparent), at, size.maxDimension * 0.55f))
        }
    }
}
