package sh.hnet.reader.ui.reading

import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import sh.hnet.reader.document.Preview
import sh.hnet.reader.pages.DarkTone
import sh.hnet.reader.pages.PageLook

/**
 * The colors pages are shown in (SPEC §6.4): as the document has them, on white paper; or in dark pages turned over by [tone], which needs no new drawing.
 *
 * @param ground What the pages lie on
 */
@Immutable
class PageColors(val paper: Color, val ground: Color, val tone: DarkTone?) {
    val isDark: Boolean get() = tone != null

    /** [color] of a page as it is shown at a point of it, in fractions of its size; [look] is null until it is known. */
    fun shown(color: Int, look: PageLook?, across: Double, down: Double): Color = when {
        tone == null -> Color(color)
        look == null -> paper
        look.isPhoto(across, down) -> Color(DarkTone.dimmed(color) or OPAQUE)
        else -> Color(tone.turned(color, look.white) or OPAQUE)
    }

    private companion object {
        const val OPAQUE = 0xFF shl 24
    }
}

/** Dark pages have the colors of the dark theme, also when the app is in the light one: dark means the same everywhere. */
@Composable
fun rememberPageColors(dark: Boolean): PageColors {
    val context = LocalContext.current
    val ground = MaterialTheme.colorScheme.surfaceDim
    // The system's palette comes with a new configuration
    return remember(dark, context, LocalConfiguration.current, ground) {
        if (!dark) return@remember PageColors(Color.White, ground, null)
        val scheme = dynamicDarkColorScheme(context)
        PageColors(scheme.surfaceContainerLow, scheme.surfaceDim, DarkTone(scheme.surfaceContainerLow.toArgb(), scheme.onSurface.toArgb()))
    }
}

/** What stands on the pages themselves takes its colors from the theme they are in. */
@Composable
fun PageTheme(dark: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scheme = if (dark) remember(context, LocalConfiguration.current) { dynamicDarkColorScheme(context) } else MaterialTheme.colorScheme
    MaterialTheme(colorScheme = scheme, content = content)
}

/** How a picture of a page is laid on the paper. */
sealed interface Print {
    /** [image] or a piece of it, stretched over [size] from [at]. */
    fun DrawScope.draw(image: ImageBitmap, at: IntOffset, size: IntSize, alpha: Float = 1f)
}

private data object Plain : Print {
    override fun DrawScope.draw(image: ImageBitmap, at: IntOffset, size: IntSize, alpha: Float) = drawImage(image, dstOffset = at, dstSize = size, alpha = alpha)
}

private data object Dimmed : Print {
    private val filter = ColorFilter.colorMatrix(ColorMatrix().apply { setToScale(DarkTone.DIMMED, DarkTone.DIMMED, DarkTone.DIMMED, 1f) })

    override fun DrawScope.draw(image: ImageBitmap, at: IntOffset, size: IntSize, alpha: Float) = drawImage(image, dstOffset = at, dstSize = size, alpha = alpha, colorFilter = filter)
}

private class Turned(private val tone: DarkTone, private val white: Int) : Print {
    override fun DrawScope.draw(image: ImageBitmap, at: IntOffset, size: IntSize, alpha: Float) {
        val shader = shader
        shader.setInputShader(
            "page",
            BitmapShader(image.asAndroidBitmap(), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                filterMode = if (size.width == image.width && size.height == image.height) BitmapShader.FILTER_MODE_NEAREST else BitmapShader.FILTER_MODE_LINEAR
                setLocalMatrix(
                    Matrix().apply {
                        setScale(size.width.toFloat() / image.width, size.height.toFloat() / image.height)
                        postTranslate(at.x.toFloat(), at.y.toFloat())
                    }
                )
            },
        )
        shader.setFloatUniform("white", DarkTone.linear(white).map { it.toFloat() }.toFloatArray())
        shader.setFloatUniform("paper", tone.paper.map { it.toFloat() }.toFloatArray())
        shader.setFloatUniform("ink", tone.ink.map { it.toFloat() }.toFloatArray())
        drawRect(ShaderBrush(shader), Offset(at.x.toFloat(), at.y.toFloat()), Size(size.width.toFloat(), size.height.toFloat()), alpha)
    }

    private companion object {
        /** One for all pictures, on the main thread: what is drawn keeps the values it was drawn with. */
        val shader by lazy(LazyThreadSafetyMode.NONE) { RuntimeShader(TURNED_OVER) }
    }
}

/** [DarkTone.turned] for every pixel: the two have to stay the same. */
private const val TURNED_OVER = """
uniform shader page;
uniform float3 white;
uniform float3 paper;
uniform float3 ink;

float3 toLab(float3 c) {
    float3 cone = float3(dot(c, float3(0.4122214708, 0.5363325363, 0.0514459929)), dot(c, float3(0.2119034982, 0.6806995451, 0.1073969566)), dot(c, float3(0.0883024619, 0.2817188376, 0.6299787005)));
    cone = pow(max(cone, float3(0.0)), float3(1.0 / 3.0));
    return float3(dot(cone, float3(0.2104542553, 0.7936177850, -0.0040720468)), dot(cone, float3(1.9779984951, -2.4285922050, 0.4505937099)), dot(cone, float3(0.0259040371, 0.7827717662, -0.8086757660)));
}

float3 fromLab(float3 lab) {
    float3 cone = float3(dot(lab, float3(1.0, 0.3963377774, 0.2158037573)), dot(lab, float3(1.0, -0.1055613458, -0.0638541728)), dot(lab, float3(1.0, -0.0894841775, -1.2914855480)));
    cone = cone * cone * cone;
    return float3(dot(cone, float3(4.0767416621, -3.3077115913, 0.2309699292)), dot(cone, float3(-1.2684380046, 2.6097574011, -0.3413193965)), dot(cone, float3(-0.0041960863, -0.7034186147, 1.7076147010)));
}

float isShown(float3 c) {
    return min(c.r, min(c.g, c.b)) >= -0.001 && max(c.r, max(c.g, c.b)) <= 1.001 ? 1.0 : 0.0;
}

half4 main(float2 at) {
    half4 print = page.eval(at);
    float3 from = toLab(min(float3(toLinearSrgb(print.rgb)) / max(white, float3(0.05)), float3(1.0)));
    float3 to = mix(ink, paper, from.x * sqrt(from.x));
    float3 color = fromLab(to + float3(0.0, from.yz));
    if (isShown(color) < 0.5) {
        float low = 0.0;
        float high = 1.0;
        for (int i = 0; i < 6; i++) {
            float middle = (low + high) / 2.0;
            if (isShown(fromLab(to + float3(0.0, from.yz * middle))) > 0.5) { low = middle; } else { high = middle; }
        }
        color = fromLab(to + float3(0.0, from.yz * low));
    }
    return half4(fromLinearSrgb(half3(clamp(color, 0.0, 1.0))) * print.a, print.a);
}
"""

/** What a fraction of a page may be off by. */
private const val EVEN = 0.001

/**
 * The paper of a page that lies at [at] and is [size] large, as opaque as [alpha] says, with what [print] puts on it. In dark pages that is asked for twice: for the print, and for the photos, which aren't turned over (LOGIKA §5d). Until the page's [look] is known the paper stays blank: a photo mustn't show turned over even for a moment.
 */
fun DrawScope.drawPaper(colors: PageColors, look: PageLook?, at: IntOffset, size: IntSize, alpha: Float = 1f, print: DrawScope.(Print) -> Unit) {
    drawRect(colors.paper, Offset(at.x.toFloat(), at.y.toFloat()), Size(size.width.toFloat(), size.height.toFloat()), alpha)
    if (colors.tone == null) return print(Plain)
    if (look == null) return
    class Edges(val left: Float, val top: Float, val right: Float, val bottom: Float)
    // Every pixel a photo touches is its own, as the system draws it: one left out would be a bright line beside a dark photo
    fun first(from: Int, length: Int, part: Double) = from + floor(part * length + EVEN).toFloat()
    fun last(from: Int, length: Int, part: Double) = from + ceil(part * length - EVEN).toFloat()
    val photos = look.photos.map { Edges(first(at.x, size.width, it.left), first(at.y, size.height, it.top), last(at.x, size.width, it.right), last(at.y, size.height, it.bottom)) }
    withTransform({ photos.forEach { clipRect(it.left, it.top, it.right, it.bottom, ClipOp.Difference) } }) { print(Turned(colors.tone, look.white)) }
    photos.forEach { clipRect(it.left, it.top, it.right, it.bottom) { print(Dimmed) } }
}

/** A picture of the start screen, [size] large at [at]. */
fun DrawScope.drawPreview(preview: Preview.Drawn, colors: PageColors, at: IntOffset, size: IntSize, alpha: Float = 1f) {
    if (colors.tone == null) return with(Plain) { draw(preview.image, at, size, alpha) }
    val scale = size.width.toDouble() / preview.image.width
    fun down(pixels: Int) = at.y + (pixels * scale).roundToInt()
    for (part in preview.parts) clipRect(at.x.toFloat(), down(part.from).toFloat(), (at.x + size.width).toFloat(), down(part.until).toFloat()) {
        val top = down(part.pageTop)
        drawPaper(colors, part.look, IntOffset(at.x, top), IntSize(size.width, down(part.pageTop + part.pageHeight) - top), alpha) { with(it) { draw(preview.image, at, size, alpha) } }
    }
}
