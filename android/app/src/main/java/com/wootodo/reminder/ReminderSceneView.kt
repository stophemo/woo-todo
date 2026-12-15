package com.wootodo.reminder

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * 全屏提醒的情景背景：按时间、季节、天气绘制渐变天空、光晕、日月、远景与动态粒子。
 * 同一情景每天也会依据种子改变粒子与光源位置，避免看起来一成不变。
 */
class ReminderSceneView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private var scene: ReminderScene? = null
    private var isDay = true
    private var seed = 1
    private var stars: List<Star> = emptyList()
    private var flakes: List<Flake> = emptyList()
    private var drops: List<Drop> = emptyList()
    private var fireflies: List<Drift> = emptyList()
    private var petals: List<Drift> = emptyList()
    private var leaves: List<Drift> = emptyList()
    private var motes: List<Drift> = emptyList()
    private var clouds: List<Cloud> = emptyList()
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val hillPath = Path()
    private val ovalRect = RectF()
    private var skyShader: Shader? = null
    private var glowShader: Shader? = null
    private var scrimShader: Shader? = null
    private var mistShader: Shader? = null
    private var cloudShader: Shader? = null
    private var glowCx = 0f
    private var glowCy = 0f
    private var celestialCx = 0f
    private var celestialCy = 0f
    private var startAt = 0L
    private var animating = false
    private val reducedMotion by lazy {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
    private val frame = object : Runnable {
        override fun run() {
            if (!animating) return
            invalidate()
            postOnAnimation(this)
        }
    }

    fun setScene(selection: ReminderSceneSelection, seed: Int) {
        scene = selection.scene
        isDay = selection.isDay
        this.seed = seed
        generateParticles(selection.scene, seed)
        rebuildShaders()
        startAt = SystemClock.uptimeMillis()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startAt = SystemClock.uptimeMillis()
        if (!reducedMotion) {
            animating = true
            removeCallbacks(frame)
            postOnAnimation(frame)
        }
    }

    override fun onDetachedFromWindow() {
        animating = false
        removeCallbacks(frame)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShaders()
    }

    private fun elapsedSeconds(): Float {
        if (reducedMotion) return 0f
        return ((SystemClock.uptimeMillis() - startAt).coerceAtLeast(0L)) / 1000f
    }

    private fun rebuildShaders() {
        val current = scene ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        skyShader = LinearGradient(
            0f,
            0f,
            0f,
            h,
            intArrayOf(current.skyTop, current.skyMid, current.skyBottom),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP,
        )
        val (glowX, glowY) = glowPosition(current)
        glowCx = w * glowX
        glowCy = h * glowY
        val glowRadius = max(w, h) * 0.62f
        glowShader = RadialGradient(
            glowCx,
            glowCy,
            glowRadius,
            intArrayOf(
                withAlpha(current.glowColor, 0.52f),
                withAlpha(current.glowColor, 0.16f),
                withAlpha(current.glowColor, 0f),
            ),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP,
        )
        val (celestialX, celestialY) = celestialPosition(current)
        celestialCx = w * celestialX
        celestialCy = h * celestialY
        scrimShader = LinearGradient(
            0f,
            0f,
            0f,
            h,
            intArrayOf(
                Color.argb(78, 0, 0, 0),
                Color.argb(12, 0, 0, 0),
                Color.argb(52, 0, 0, 0),
                Color.argb(150, 0, 0, 0),
            ),
            floatArrayOf(0f, 0.30f, 0.68f, 1f),
            Shader.TileMode.CLAMP,
        )
        mistShader = LinearGradient(
            0f,
            0f,
            w,
            0f,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb(28, 255, 255, 255),
                Color.argb(18, 255, 255, 255),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.38f, 0.65f, 1f),
            Shader.TileMode.CLAMP,
        )
        cloudShader = RadialGradient(
            0f,
            0f,
            1f,
            intArrayOf(
                Color.argb(255, 255, 255, 255),
                Color.argb(140, 255, 255, 255),
                Color.argb(0, 255, 255, 255),
            ),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    private fun glowPosition(scene: ReminderScene): Pair<Float, Float> {
        val jitterX = ((seed % 7) - 3) * 0.014f
        val jitterY = ((seed % 5) - 2) * 0.010f
        return when (scene.key) {
            ReminderSceneCatalog.DAWN.key -> 0.26f + jitterX to 0.26f + jitterY
            ReminderSceneCatalog.SUNSET.key -> 0.74f + jitterX to 0.30f + jitterY
            ReminderSceneCatalog.NIGHT.key,
            ReminderSceneCatalog.SUMMER_NIGHT.key,
            ReminderSceneCatalog.SNOW.key,
            -> 0.74f + jitterX to 0.20f + jitterY
            ReminderSceneCatalog.RAIN.key,
            ReminderSceneCatalog.CLOUDY.key,
            ReminderSceneCatalog.FOG.key,
            -> 0.5f + jitterX to 0.28f + jitterY
            else -> 0.78f + jitterX to 0.17f + jitterY
        }
    }

    private fun celestialPosition(scene: ReminderScene): Pair<Float, Float> = when (scene.key) {
        ReminderSceneCatalog.DAWN.key -> 0.26f to 0.30f
        ReminderSceneCatalog.SUNSET.key -> 0.74f to 0.34f
        ReminderSceneCatalog.NIGHT.key,
        ReminderSceneCatalog.SUMMER_NIGHT.key,
        ReminderSceneCatalog.SNOW.key,
        -> 0.74f to 0.21f
        else -> 0.78f to 0.18f
    }

    private fun generateParticles(current: ReminderScene, seed: Int) {
        val random = Random(seed * 7919 + current.key.hashCode())
        val effects = current.effects
        stars = if (SceneEffect.STARS in effects) {
            List(78) {
                Star(
                    x = random.nextFloat(),
                    y = random.nextFloat() * 0.72f,
                    radius = (0.7f + random.nextFloat() * 1.6f) * density,
                    phase = random.nextFloat() * 6.283f,
                    speed = 0.4f + random.nextFloat() * 1.7f,
                    alpha = 0.35f + random.nextFloat() * 0.62f,
                )
            }
        } else {
            emptyList()
        }
        flakes = if (SceneEffect.SNOW in effects) {
            List(58) {
                Flake(
                    x = random.nextFloat(),
                    y = random.nextFloat(),
                    speed = 0.032f + random.nextFloat() * 0.055f,
                    sway = 0.5f + random.nextFloat() * 1.2f,
                    phase = random.nextFloat() * 6.283f,
                    size = (1.2f + random.nextFloat() * 2.4f) * density,
                    alpha = 0.30f + random.nextFloat() * 0.52f,
                )
            }
        } else {
            emptyList()
        }
        drops = if (SceneEffect.RAIN in effects) {
            List(62) {
                Drop(
                    x = random.nextFloat(),
                    y = random.nextFloat(),
                    speed = 0.72f + random.nextFloat() * 0.55f,
                    length = (13f + random.nextFloat() * 22f) * density,
                    alpha = 0.14f + random.nextFloat() * 0.24f,
                )
            }
        } else {
            emptyList()
        }
        fireflies = if (SceneEffect.FIREFLIES in effects) {
            List(22) {
                Drift(
                    x = 0.06f + random.nextFloat() * 0.88f,
                    y = 0.24f + random.nextFloat() * 0.55f,
                    size = (1.4f + random.nextFloat() * 1.4f) * density,
                    phase = random.nextFloat() * 6.283f,
                    speed = 0.35f + random.nextFloat() * 0.7f,
                    alpha = 0.55f + random.nextFloat() * 0.45f,
                    color = 0xFFFFE7A3.toInt(),
                )
            }
        } else {
            emptyList()
        }
        val petalColors = intArrayOf(0xFFFFD2DD.toInt(), 0xFFFFBDD0.toInt(), 0xFFF7AFC4.toInt())
        petals = if (SceneEffect.PETALS in effects) {
            List(28) {
                Drift(
                    x = random.nextFloat(),
                    y = random.nextFloat(),
                    size = (5f + random.nextFloat() * 4.5f) * density,
                    phase = random.nextFloat() * 6.283f,
                    speed = 0.035f + random.nextFloat() * 0.045f,
                    alpha = 0.45f + random.nextFloat() * 0.42f,
                    color = petalColors[random.nextInt(petalColors.size)],
                )
            }
        } else {
            emptyList()
        }
        val leafColors = intArrayOf(0xFFFFB168.toInt(), 0xFFE58A4E.toInt(), 0xFFD9753B.toInt())
        leaves = if (SceneEffect.LEAVES in effects) {
            List(24) {
                Drift(
                    x = random.nextFloat(),
                    y = random.nextFloat(),
                    size = (5.5f + random.nextFloat() * 4.5f) * density,
                    phase = random.nextFloat() * 6.283f,
                    speed = 0.04f + random.nextFloat() * 0.05f,
                    alpha = 0.42f + random.nextFloat() * 0.42f,
                    color = leafColors[random.nextInt(leafColors.size)],
                )
            }
        } else {
            emptyList()
        }
        motes = if (SceneEffect.SUN_HAZE in effects) {
            List(26) {
                Drift(
                    x = random.nextFloat(),
                    y = 0.08f + random.nextFloat() * 0.7f,
                    size = (0.9f + random.nextFloat() * 1.4f) * density,
                    phase = random.nextFloat() * 6.283f,
                    speed = 0.12f + random.nextFloat() * 0.22f,
                    alpha = 0.10f + random.nextFloat() * 0.22f,
                    color = 0xFFFFF3D6.toInt(),
                )
            }
        } else {
            emptyList()
        }
        clouds = if (SceneEffect.CLOUDS in effects) {
            List(5) {
                Cloud(
                    x = random.nextFloat(),
                    y = 0.16f + random.nextFloat() * 0.40f,
                    scale = 0.65f + random.nextFloat() * 0.8f,
                    speed = 0.006f + random.nextFloat() * 0.010f,
                    alpha = 0.05f + random.nextFloat() * 0.07f,
                )
            }
        } else {
            emptyList()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val current = scene ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val t = elapsedSeconds()

        paint.shader = skyShader
        paint.alpha = 255
        canvas.drawRect(0f, 0f, w, h, paint)

        paint.shader = glowShader
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null

        drawHills(canvas, current, w, h)
        drawClouds(canvas, t, w, h)
        drawMist(canvas, t, w, h)
        drawCelestial(canvas, current, t)

        paint.shader = scrimShader
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null

        drawStars(canvas, t, w, h)
        drawMotes(canvas, t, w, h)
        drawSnow(canvas, t, w, h)
        drawRain(canvas, t, w, h)
        drawFireflies(canvas, t, w, h)
        drawPetals(canvas, t, w, h, leafMode = false)
        drawPetals(canvas, t, w, h, leafMode = true)
    }

    private fun drawHills(canvas: Canvas, current: ReminderScene, w: Float, h: Float) {
        val farColor = blendColor(current.skyBottom, Color.BLACK, 0.30f)
        hillPath.reset()
        hillPath.moveTo(0f, h * 0.80f)
        hillPath.cubicTo(w * 0.16f, h * 0.73f, w * 0.34f, h * 0.84f, w * 0.52f, h * 0.78f)
        hillPath.cubicTo(w * 0.68f, h * 0.73f, w * 0.84f, h * 0.82f, w, h * 0.76f)
        hillPath.lineTo(w, h)
        hillPath.lineTo(0f, h)
        hillPath.close()
        paint.color = withAlpha(farColor, 0.72f)
        canvas.drawPath(hillPath, paint)
        val nearColor = blendColor(current.skyBottom, Color.BLACK, 0.52f)
        hillPath.reset()
        hillPath.moveTo(0f, h * 0.90f)
        hillPath.cubicTo(w * 0.22f, h * 0.83f, w * 0.38f, h * 0.93f, w * 0.58f, h * 0.88f)
        hillPath.cubicTo(w * 0.76f, h * 0.84f, w * 0.88f, h * 0.92f, w, h * 0.88f)
        hillPath.lineTo(w, h)
        hillPath.lineTo(0f, h)
        hillPath.close()
        paint.color = withAlpha(nearColor, 0.86f)
        canvas.drawPath(hillPath, paint)
    }

    private fun drawClouds(canvas: Canvas, t: Float, w: Float, h: Float) {
        if (clouds.isEmpty()) return
        val shader = cloudShader ?: return
        clouds.forEach { cloud ->
            val span = w * 1.35f
            val baseX = ((cloud.x * span + t * cloud.speed * span) % span) - w * 0.18f
            val cy = cloud.y * h + sin(t * 0.05f + cloud.x * 9f) * 4f * density
            val radiusX = 78f * density * cloud.scale
            val radiusY = 27f * density * cloud.scale
            paint.shader = shader
            paint.alpha = (cloud.alpha * 3.2f * 255f).toInt().coerceIn(8, 110)
            val offsets = floatArrayOf(-0.92f, -0.18f, 0.58f, 1.12f)
            val scales = floatArrayOf(0.72f, 0.95f, 1.0f, 0.62f)
            for (index in offsets.indices) {
                canvas.save()
                canvas.translate(baseX + offsets[index] * radiusX, cy)
                canvas.scale(radiusX * scales[index], radiusY * scales[index])
                canvas.drawCircle(0f, 0f, 1f, paint)
                canvas.restore()
            }
        }
        paint.shader = null
        paint.alpha = 255
    }

    private fun drawMist(canvas: Canvas, t: Float, w: Float, h: Float) {
        val current = scene ?: return
        if (SceneEffect.MIST !in current.effects) return
        paint.shader = mistShader
        for (index in 0..2) {
            val bandHeight = h * 0.19f
            val top = h * (0.55f + 0.105f * index) + sin(t * 0.12f + index * 1.7f) * 6f * density
            val drift = sin(t * 0.05f + index * 2.1f) * w * 0.08f
            canvas.drawRect(-w * 0.12f + drift, top, w * 1.12f + drift, top + bandHeight, paint)
        }
        paint.shader = null
    }

    private fun drawCelestial(canvas: Canvas, current: ReminderScene, t: Float) {
        val celestial = when (current.celestial) {
            SceneCelestial.NONE -> return
            SceneCelestial.AUTO -> if (isDay) SceneCelestial.SUN else SceneCelestial.MOON
            else -> current.celestial
        }
        val cx = celestialCx
        val cy = celestialCy
        if (celestial == SceneCelestial.SUN) {
            val haloRadius = 112f * density
            val haloShader = RadialGradient(
                cx,
                cy,
                haloRadius,
                intArrayOf(
                    withAlpha(current.glowColor, 0.46f),
                    withAlpha(current.glowColor, 0.14f),
                    withAlpha(current.glowColor, 0f),
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP,
            )
            paint.shader = haloShader
            canvas.drawCircle(cx, cy, haloRadius, paint)
            paint.shader = null
            val discRadius = if (current.key == ReminderSceneCatalog.SUNSET.key) 34f * density else 25f * density
            paint.color = blendColor(current.glowColor, Color.WHITE, 0.62f)
            canvas.drawCircle(cx, cy, discRadius, paint)
            paint.color = withAlpha(Color.WHITE, 0.35f)
            canvas.drawCircle(cx - discRadius * 0.18f, cy - discRadius * 0.18f, discRadius * 0.55f, paint)
        } else {
            val haloRadius = 74f * density
            val haloShader = RadialGradient(
                cx,
                cy,
                haloRadius,
                intArrayOf(
                    withAlpha(blendColor(current.glowColor, Color.WHITE, 0.7f), 0.34f),
                    withAlpha(current.glowColor, 0.08f),
                    withAlpha(current.glowColor, 0f),
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP,
            )
            paint.shader = haloShader
            canvas.drawCircle(cx, cy, haloRadius, paint)
            paint.shader = null
            val discRadius = 21f * density
            paint.color = blendColor(current.glowColor, Color.WHITE, 0.86f)
            canvas.drawCircle(cx, cy, discRadius, paint)
            paint.color = withAlpha(current.skyMid, 0.07f)
            canvas.drawCircle(cx + discRadius * 0.32f, cy + discRadius * 0.22f, discRadius * 0.16f, paint)
            canvas.drawCircle(cx - discRadius * 0.28f, cy - discRadius * 0.18f, discRadius * 0.10f, paint)
        }
    }

    private fun drawStars(canvas: Canvas, t: Float, w: Float, h: Float) {
        if (stars.isEmpty()) return
        stars.forEach { star ->
            val twinkle = 0.55f + 0.45f * sin(t * star.speed + star.phase)
            paint.color = withAlpha(Color.WHITE, star.alpha * twinkle)
            canvas.drawCircle(star.x * w, star.y * h, star.radius, paint)
        }
    }

    private fun drawMotes(canvas: Canvas, t: Float, w: Float, h: Float) {
        if (motes.isEmpty()) return
        motes.forEach { mote ->
            val x = (mote.x + sin(t * mote.speed * 0.8f + mote.phase) * 0.06f + t * 0.004f) % 1.08f
            val y = (mote.y - t * mote.speed * 0.012f + 1.2f) % 1.0f
            val pulse = 0.6f + 0.4f * sin(t * mote.speed * 2.2f + mote.phase)
            paint.color = withAlpha(mote.color, mote.alpha * pulse)
            canvas.drawCircle(x * w, y * h, mote.size, paint)
        }
    }

    private fun drawSnow(canvas: Canvas, t: Float, w: Float, h: Float) {
        if (flakes.isEmpty()) return
        flakes.forEach { flake ->
            val y = ((flake.y + t * flake.speed) % 1.12f) - 0.06f
            val x = flake.x + sin(t * flake.sway + flake.phase) * 0.028f
            paint.color = withAlpha(0xFFF4F8FF.toInt(), flake.alpha)
            canvas.drawCircle(x * w, y * h, flake.size, paint)
        }
    }

    private fun drawRain(canvas: Canvas, t: Float, w: Float, h: Float) {
        if (drops.isEmpty()) return
        strokePaint.color = withAlpha(0xFFBFE9F2.toInt(), 0.22f)
        strokePaint.strokeWidth = 1.2f * density
        drops.forEach { drop ->
            val y = ((drop.y + t * drop.speed) % 1.16f) - 0.08f
            val x = (drop.x - y * 0.035f + 1.0f) % 1.0f
            strokePaint.color = withAlpha(0xFFBFE9F2.toInt(), drop.alpha)
            val startX = x * w + drop.length * 0.16f
            val startY = y * h
            canvas.drawLine(
                startX,
                startY,
                startX - drop.length * 0.32f,
                startY + drop.length,
                strokePaint,
            )
        }
    }

    private fun drawFireflies(canvas: Canvas, t: Float, w: Float, h: Float) {
        if (fireflies.isEmpty()) return
        fireflies.forEach { fly ->
            val x = fly.x + sin(t * fly.speed + fly.phase) * 0.055f
            val y = fly.y + cos(t * fly.speed * 0.72f + fly.phase * 1.3f) * 0.038f
            val pulse = 0.32f + 0.68f * (0.5f + 0.5f * sin(t * 1.7f + fly.phase * 2.6f))
            val px = x * w
            val py = y * h
            paint.color = withAlpha(fly.color, 0.16f * fly.alpha * pulse)
            canvas.drawCircle(px, py, fly.size * 4.2f, paint)
            paint.color = withAlpha(fly.color, fly.alpha * pulse)
            canvas.drawCircle(px, py, fly.size, paint)
        }
    }

    private fun drawPetals(canvas: Canvas, t: Float, w: Float, h: Float, leafMode: Boolean) {
        val list = if (leafMode) leaves else petals
        if (list.isEmpty()) return
        val aspect = if (leafMode) 0.42f else 0.32f
        list.forEach { item ->
            val y = ((item.y + t * item.speed) % 1.12f) - 0.06f
            val x = item.x + sin(t * item.speed * 26f + item.phase) * 0.05f +
                cos(t * 0.35f + item.phase) * 0.02f
            val rotation = (item.phase * 57f + t * (if (leafMode) 75f else 55f)) % 360f
            val px = x * w
            val py = y * h
            val halfWidth = item.size
            val halfHeight = item.size * aspect
            canvas.save()
            canvas.translate(px, py)
            canvas.rotate(rotation)
            ovalRect.set(-halfWidth, -halfHeight, halfWidth, halfHeight)
            paint.color = withAlpha(item.color, item.alpha)
            canvas.drawOval(ovalRect, paint)
            if (leafMode) {
                strokePaint.color = withAlpha(Color.BLACK, 0.14f)
                strokePaint.strokeWidth = 0.7f * density
                canvas.drawLine(-halfWidth * 0.85f, 0f, halfWidth * 0.85f, 0f, strokePaint)
            }
            canvas.restore()
        }
    }

    private data class Star(
        val x: Float,
        val y: Float,
        val radius: Float,
        val phase: Float,
        val speed: Float,
        val alpha: Float,
    )

    private data class Flake(
        val x: Float,
        val y: Float,
        val speed: Float,
        val sway: Float,
        val phase: Float,
        val size: Float,
        val alpha: Float,
    )

    private data class Drop(
        val x: Float,
        val y: Float,
        val speed: Float,
        val length: Float,
        val alpha: Float,
    )

    private data class Drift(
        val x: Float,
        val y: Float,
        val size: Float,
        val phase: Float,
        val speed: Float,
        val alpha: Float,
        val color: Int,
    )

    private data class Cloud(
        val x: Float,
        val y: Float,
        val scale: Float,
        val speed: Float,
        val alpha: Float,
    )

    private companion object {
        fun withAlpha(color: Int, alpha: Float): Int = Color.argb(
            (alpha.coerceIn(0f, 1f) * 255f).toInt(),
            Color.red(color),
            Color.green(color),
            Color.blue(color),
        )

        fun blendColor(from: Int, to: Int, ratio: Float): Int {
            val t = ratio.coerceIn(0f, 1f)
            return Color.rgb(
                (Color.red(from) * (1f - t) + Color.red(to) * t).toInt(),
                (Color.green(from) * (1f - t) + Color.green(to) * t).toInt(),
                (Color.blue(from) * (1f - t) + Color.blue(to) * t).toInt(),
            )
        }
    }
}
