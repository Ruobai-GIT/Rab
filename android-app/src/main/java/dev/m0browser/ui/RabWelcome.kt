package dev.m0browser.ui

import android.animation.ValueAnimator
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.m0browser.ui.RabIntro.ease
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val IntroSaver = Saver<Animatable<Float, AnimationVector1D>, Float>(
    save = { it.value },
    restore = {
        Animatable(if (ValueAnimator.areAnimatorsEnabled()) it.coerceIn(0f, RabIntro.Duration.toFloat())
            else RabIntro.Duration.toFloat())
    },
)

/** This layer remains mounted across all three steps. The dial, the pools of
 * light and the page indicator follow the same motion, including reversals. */
@Composable
internal fun RabWelcome(role: RabBrowserRole, rgb: Int, choose: (Int) -> Unit, customize: () -> Unit,
    depart: State<Float>, closing: Boolean, finish: () -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    val intro = rememberSaveable(saver = IntroSaver) {
        Animatable(if (ValueAnimator.areAnimatorsEnabled()) 0f else RabIntro.Duration.toFloat())
    }
    LaunchedEffect(intro) {
        val end = RabIntro.Duration.toFloat()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            intro.snapTo(end)
        } else if (intro.value < end) {
            val remaining = (end - intro.value).roundToInt().coerceAtLeast(1)
            intro.animateTo(end, tween(remaining, easing = LinearEasing))
        }
    }
    val dial = remember { mutableStateOf<Offset?>(null) }
    // A tap on Back can arrive halfway through the rise. Keep its velocity
    // and brake before descending, without bouncing past either resting point.
    val position = animateFloatAsState(step.toFloat(),
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 400f),
        visibilityThreshold = .001f, label = "compass position")
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .4f
    val accent = animateColorAsState(colors.primary, tween(320, easing = SafariMotion.settle), label = "welcome tint")
    val sky = if (dark) Color(0xFF101018) else Color(0xFFF9F9FF)
    val backdropClock by intro.asState().introWindow(0f, RabIntro.DriftEnd)
    fun back() { if (step > 0) step-- else finish() }
    BackHandler { if (!closing) back() }
    BoxWithConstraints(Modifier.fillMaxSize().blockWhen(closing)
        .testTag("welcome").semantics { paneTitle = "欢迎使用 Rab" }) {
        val wide = maxWidth >= 620.dp && maxWidth > maxHeight * 1.18f
        val compact = maxHeight < 680.dp
        val hero = when {
            wide -> minOf(maxHeight * .50f, maxWidth * .26f, 244.dp)
            maxHeight < 570.dp -> 106.dp
            compact -> 144.dp
            maxHeight < 760.dp -> 172.dp
            else -> 220.dp
        }.coerceAtMost((maxWidth - 42.dp).coerceAtLeast(0.dp) * .71f)
        // Only the very soft pools of light share a small compositing layer.
        // Keep the aperture, dial, lettering and controls at window resolution.
        Box(Modifier.matchParentSize().graphicsLayer().revealFromDial(dial, depart, sky).drawWithCache {
            val stride = (size.maxDimension / 240f).coerceAtLeast(1f)
            val w = size.width / stride
            val h = size.height / stride
            // One texel of bleed on every side keeps the filtered edges opaque.
            val padded = IntSize(ceil(w).toInt() + 2, ceil(h).toInt() + 2)
            val lights = obtainGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }
            val strength = if (dark) .23f else .18f
            val wash = accent.value
            val r = maxOf(w * .92f, h * .52f, 1f)
            fun light(color: Color) = Brush.radialGradient(listOf(color, color.copy(0f)), Offset.Zero, r)
            val tint = light(wash)
            val blue = light(Color(0xFF75CEFF))
            onDrawBehind {
                val ms = backdropClock
                val t = ease(ms, 0f, RabIntro.SkyEnd)
                val journey = position.value / 2f
                if (t <= 0f) {
                    drawRect(colors.background)
                    return@onDrawBehind
                }
                val drift = 1f - ease(ms, RabIntro.DriftStart, RabIntro.DriftEnd)
                lights.record(size = padded) {
                    drawRect(lerp(colors.background, sky, t))
                    fun pool(x: Float, y: Float, brush: Brush, opacity: Float) {
                        translate(1f + x * w, 1f + y * h) { drawCircle(brush, r, Offset.Zero, opacity * t) }
                    }
                    pool(.06f + .86f * journey + .33f * drift, .12f + .13f * journey + .25f * drift, tint, strength)
                    pool(.96f - .84f * journey - .27f * drift, .51f - .18f * journey, blue, strength * .78f)
                    pool(.17f + .63f * journey, .88f, tint, strength * .52f)
                }
                scale(stride, stride, pivot = Offset.Zero) { translate(-1f, -1f) { drawLayer(lights) } }
            }
        })
        // Text input belongs to the separate color dialog. Keep this page
        // stationary while its keyboard opens, rotates and finishes closing.
        val safe = Modifier.align(Alignment.Center)
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
            .widthIn(max = if (wide) 902.dp else 510.dp).fillMaxSize()
            .padding(horizontal = if (wide) 28.dp else 21.dp).graphicsLayer {
                alpha = 1f - ease(depart.value, 0f, .32f)
            }
        val anchor = Modifier.onGloballyPositioned {
            val bounds = it.boundsInRoot()
            dial.value = if (bounds.isEmpty) null else bounds.center
        }
        // Keep the last button in one spot. A quick second tap on Next must
        // never launch a system role prompt while its new label is fading in.
        val controls: @Composable () -> Unit = {
            WelcomeActions(step, role, accent, intro.asState(), depart, compact, position,
                advance = { if (step < 2) step++ }, finish = finish)
        }
        val scroll = rememberScrollState()
        val body: @Composable (Modifier, Boolean) -> Unit = { modifier, includeLogo ->
            WelcomeBody(step, compact, rgb, choose, customize, intro.asState(), position, role, scroll, modifier) {
                if (includeLogo) WelcomeLogo(hero, intro.asState(), position, depart, accent, anchor)
            }
        }
        if (wide) {
            Row(safe, verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                Box(Modifier.weight(.42f).fillMaxHeight()) {
                    WelcomeLogo(hero, intro.asState(), position, depart, accent, anchor.align(Alignment.Center))
                    WelcomeNavigation(step, ::back, finish, Modifier.align(Alignment.TopCenter))
                }
                Column(Modifier.weight(.58f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    body(Modifier.weight(1f), false)
                    controls()
                }
            }
        } else {
            Column(safe, horizontalAlignment = Alignment.CenterHorizontally) {
                WelcomeNavigation(step, ::back, finish)
                body(Modifier.weight(1f), true)
                controls()
            }
        }
    }
}

/** Open the existing page through the compass. Clip only the sky, so neither
 * the page nor the WebView needs a screenshot, blur pass or scale transform. */
private fun Modifier.revealFromDial(dial: State<Offset?>, depart: State<Float>, sky: Color) = drawWithCache {
    val lens = Path()
    val clear = .78f
    val edge = Brush.radialGradient(
        clear to sky.copy(0f), .92f to sky.copy(.26f), .985f to sky.copy(.88f), 1f to sky,
        center = Offset.Zero, radius = 1f,
    )
    onDrawWithContent {
        val t = ease(depart.value, .18f, 1f)
        if (t <= 0f) {
            drawContent()
        } else if (t < 1f) {
            val focus = dial.value ?: center
            // Cover the farthest corner even with the dial in a side column.
            val reach = Offset(maxOf(focus.x, size.width - focus.x), maxOf(focus.y, size.height - focus.y))
            val radius = (reach.getDistance() + 1f) * t / clear
            lens.reset()
            lens.addOval(Rect(focus, radius))
            clipPath(lens, ClipOp.Difference) { this@onDrawWithContent.drawContent() }
            withTransform({
                translate(focus.x, focus.y)
                scale(radius, radius, Offset.Zero)
            }) { drawCircle(edge, 1f, Offset.Zero) }
        }
    }
}

@Composable
private fun WelcomeNavigation(step: Int, back: () -> Unit, finish: () -> Unit,
    modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        AnimatedVisibility(step > 0, Modifier.align(Alignment.CenterStart).blockWhen(step == 0),
            enter = fadeIn(tween(185)), exit = fadeOut(tween(130))) {
            GlyphButton(SafariIcons.Back, "上一步", Modifier.testTag("welcome_back").rabGlass(CircleShape, 1.dp),
                size = 19.dp, onClick = back)
        }
        AnimatedVisibility(step == 0, Modifier.align(Alignment.CenterEnd).blockWhen(step != 0),
            enter = fadeIn(tween(185)), exit = fadeOut(tween(130))) {
            TextButton(onClick = finish, modifier = Modifier.testTag("welcome_skip")) {
                Text("跳过", fontSize = 16.sp, color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun WelcomeLogo(hero: Dp, intro: State<Float>, position: State<Float>, depart: State<Float>,
    accent: State<Color>, modifier: Modifier = Modifier) {
    val cameraClock by intro.introWindow(RabIntro.PullbackStart, RabIntro.SettleEnd)
    Box(modifier.size(hero).graphicsLayer {
        // Start on the visual centre. The camera pulls back before the text
        // comes into view. Continue and Back keep the same dial mounted.
        val ms = cameraClock
        val near = 1f - ease(ms, RabIntro.PullbackStart, RabIntro.PullbackEnd)
        val settle = ease(ms, RabIntro.SettleStart, RabIntro.SettlePeak) -
            ease(ms, RabIntro.SettlePeak, RabIntro.SettleEnd)
        // A small counter-movement keeps the needle in focus around the rim.
        // Move the whole assembly so the printed and live arrows stay aligned.
        val follow = .075f * ease(ms, RabIntro.PullbackStart, RabIntro.TiltStart) *
            (1f - ease(ms, RabIntro.SweepRelease, RabIntro.TiltEnd))
        val focus = if (follow > 0f) RabIntro.point(ms) * (follow * size.minDimension) else Offset.Zero
        translationX = -focus.x
        translationY = size.height * .16f * near - focus.y
        scaleX = (1f + RabIntro.PullbackZoom * near + .008f * settle - .14f * ease(depart.value, 0f, .32f)) *
            (1f - .06f * paletteAmount(position.value))
        scaleY = scaleX
    }, contentAlignment = Alignment.Center) {
        CompassDial(intro, position, accent)
        RabFlight(intro, accent, hero)
    }
}

private fun paletteAmount(position: Float) = (1f - abs(position - 1f)).coerceIn(0f, 1f)

/** Let the caption trail the heading a little in each forward turn. Its
 * position and velocity rejoin the same spring at every stop, even on Back. */
@Suppress("NOTHING_TO_INLINE")
internal inline fun welcomeCaptionPosition(position: Float): Float {
    val distance = kotlin.math.abs(position - 1f).coerceIn(0f, 1f)
    val middle = distance * (1f - distance)
    return position - 2f * middle * middle
}

/** Reflect the same smoothstep for both labels. Only the faint ends overlap
 * (6.7% each at the midpoint), so there is no blank frame or double headline. */
@Suppress("NOTHING_TO_INLINE") // The release instrumentation APK also evaluates this curve after R8.
internal inline fun welcomeTextAlpha(paletteFraction: Float, paletteLabel: Boolean): Float {
    val fraction = if (paletteLabel) paletteFraction else 1f - paletteFraction
    val t = ((fraction - .44f) / (.82f - .44f)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** Reserve the taller label's full height. Driving both layers from the
 * current palette fraction makes a mid-turn Back retrace the same handoff. */
@Composable
private fun WelcomeTextBand(step: Int, position: State<Float>, modifier: Modifier, caption: Boolean = false,
    text: @Composable (Int) -> Unit) {
    val outer by remember(position) { derivedStateOf { if (position.value > 1f) 2 else 0 } }
    val announceOuter by remember(position, step) {
        derivedStateOf {
            val amount = paletteAmount(position.value)
            // Keep a visible fallback announced until the target outer label mounts.
            when {
                step == 1 -> false
                step == outer && amount < 1f -> true
                else -> amount < .5f
            }
        }
    }
    Layout(modifier = modifier.fillMaxWidth(), content = {
        Box(if (!announceOuter) Modifier.clearAndSetSemantics {} else Modifier,
            contentAlignment = Alignment.Center) { text(outer) }
        Box(if (announceOuter) Modifier.clearAndSetSemantics {} else Modifier,
            contentAlignment = Alignment.Center) { text(1) }
    }) { slots, bounds ->
        val upper = slots[0].measure(bounds)
        val lower = slots[1].measure(bounds)
        // Keep the two-line slot even if Rab is already the default and both
        // captions on the far side of the turn fit on a single line.
        val height = maxOf(upper.height, lower.height, if (caption) 48.sp.roundToPx() else 0)
        val distance = if (caption) 4.dp.toPx() else 6.dp.toPx()
        fun opacity(paletteLabel: Boolean): Float {
            val p = position.value
            return welcomeTextAlpha(paletteAmount(if (caption) welcomeCaptionPosition(p) else p), paletteLabel)
        }
        layout(bounds.maxWidth, height) {
            // A change in opacity or offset does not change either text layout.
            upper.placeWithLayer(0, (height - upper.height) / 2) {
                alpha = opacity(paletteLabel = false)
                translationY = -distance * (1f - alpha)
            }
            lower.placeWithLayer(0, (height - lower.height) / 2) {
                alpha = opacity(paletteLabel = true)
                translationY = distance * (1f - alpha)
            }
        }
    }
}

@Composable
private fun WelcomeBody(step: Int, compact: Boolean, rgb: Int, choose: (Int) -> Unit, customize: () -> Unit,
    intro: State<Float>, position: State<Float>, role: RabBrowserRole, scroll: ScrollState, modifier: Modifier,
    logo: @Composable () -> Unit) {
    val padding = if (compact) 5.dp else 12.dp
    val gap = if (compact) 2.dp else 10.dp
    val bleed = 16.dp
    val shown by remember(position) { derivedStateOf { paletteAmount(position.value) > 0f } }
    val ready by remember(position) { derivedStateOf { abs(position.value - 1f) <= RabIntro.StepTolerance } }
    Layout(modifier = modifier.fillMaxWidth().testTag("welcome_viewport").verticalScroll(scroll), content = {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            logo()
            WelcomeCopy(step, compact, intro, position, role, padding)
        }
        if (step == 1 || shown) {
            // The outer margin is part of the fading layer, not the touch target.
            RabPalette(rgb, choose, customize, Modifier.padding(bleed).widthIn(max = 382.dp)
                .testTag("welcome_palette").blockWhen(step != 1 || !ready)
                // A platform elevation shadow can show its rectangular interior
                // through the translucent card. Keep the glass rim as its edge.
                .rabGlass(RoundedCornerShape(27.dp), blurred = true),
                customViewportHeight = if (step == 1 && ready) scroll.viewportSize else 0)
        }
    }) { slots, limits ->
        val header = slots[0].measure(limits.copy(minHeight = 0))
        val outset = bleed.roundToPx()
        val card = slots.getOrNull(1)?.measure(limits.copy(minWidth = 0, minHeight = 0,
            maxWidth = limits.maxWidth + outset * 2))
        val extra = if (card == null) 0 else card.height - outset * 2 + gap.roundToPx()
        // The weighted scroll viewport supplies the minimum height. Centre each
        // resting pose independently. Only overflow needs a changing scroll range.
        val room = (limits.minHeight - header.height).coerceAtLeast(0)
        val closed = room / 2
        val open = ((room - extra) / 2).coerceAtLeast(0)
        val height = if (extra <= room) maxOf(header.height, limits.minHeight) else
            maxOf(limits.minHeight, header.height + (extra * paletteAmount(position.value)).roundToInt())
        val bottom = padding.roundToPx()
        val travel = (open + bottom - 10.dp.toPx()).coerceIn(0f, 14.dp.toPx())
        val clearance = (bottom + gap.roundToPx()).toFloat().coerceAtLeast(1f)
        layout(limits.maxWidth, height) {
            val t = paletteAmount(position.value)
            val remaining = (closed - open) * (1f - t) * (1f - .5f * t)
            header.place(0, open + remaining.roundToInt())
            if (card != null) {
                // Never push the card through the viewport edge. Hold its lower
                // corners inside the frame and reveal it as the last line clears.
                val slide = travel * (1f - ease(t, .36f, .94f))
                val reveal = ease(t, .34f, .9f) * (1f - ease(remaining - slide, 0f, clearance))
                card.placeWithLayer((limits.maxWidth - card.width) / 2, open + header.height - bottom - outset) {
                    translationY = slide
                    alpha = reveal
                }
            }
        }
    }
}

@Composable
private fun WelcomeCopy(step: Int, compact: Boolean, intro: State<Float>, position: State<Float>,
    role: RabBrowserRole, padding: Dp) {
    val colors = MaterialTheme.colorScheme
    val titleClock by intro.introWindow(RabIntro.TitleStart, RabIntro.TitleEnd)
    val subtitleClock by intro.introWindow(RabIntro.SubtitleStart, RabIntro.SubtitleEnd)
    Column(Modifier.fillMaxWidth().padding(vertical = padding), horizontalAlignment = Alignment.CenterHorizontally) {
        WelcomeTextBand(step, position, Modifier.graphicsLayer {
            val t = ease(titleClock, RabIntro.TitleStart, RabIntro.TitleEnd)
            alpha = t
            translationY = 15.dp.toPx() * (1f - t)
            scaleX = .965f + .035f * t
            scaleY = scaleX
        }) { page ->
            val title = when (page) {
                0 -> "欢迎使用 Rab"
                1 -> "选择主题色"
                else -> if (role.isDefault) "一切就绪" else "用 Rab 打开链接"
            }
            Text(title, Modifier.fillMaxWidth().testTag("welcome_title").semantics { heading(); liveRegion = LiveRegionMode.Polite },
                color = colors.onBackground, fontSize = if (compact) 26.sp else 32.sp, lineHeight = if (compact) 32.sp else 40.sp,
                letterSpacing = (-.7).sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        }
        WelcomeTextBand(step, position, Modifier.padding(horizontal = 6.dp, vertical = padding).graphicsLayer {
            val t = ease(subtitleClock, RabIntro.SubtitleStart, RabIntro.SubtitleEnd)
            alpha = t
            translationY = 12.dp.toPx() * (1f - t)
        }, caption = true) { page ->
            val subtitle = when (page) {
                0 -> "轻点地址栏，开始探索。\n双指捏拢，查看所有标签页。"
                1 -> "以后也可以在“更多”里更改。"
                else -> when {
                    role.isDefault -> "Rab 已是你的默认浏览器。"
                    role.unavailable -> "请在系统设置的默认应用中选择 Rab，\n也可以稍后再设置。"
                    else -> "设为默认后，其他应用中的网页链接\n会在 Rab 中打开。"
                }
            }
            Text(subtitle, Modifier.fillMaxWidth().testTag("welcome_subtitle"), color = colors.onSurfaceVariant,
                fontSize = 16.sp, lineHeight = 24.sp, textAlign = TextAlign.Center)
        }
    }
}

/** A held press compresses just the drawn face. Keep the hit area stable and
 * avoid leaving a dark ripple behind the next label after the finger lifts. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WelcomeButton(tag: String, fill: Color, enabled: Boolean, onClick: () -> Unit,
    content: @Composable RowScope.() -> Unit) {
    val foreground = if (fill.luminance() > .179f) Color.Black else Color.White
    val interaction = remember { MutableInteractionSource() }
    val held by interaction.collectIsPressedAsState()
    val pressure = animateFloatAsState(if (held) .976f else 1f,
        if (held) tween(90, easing = SafariMotion.settle) else spring(dampingRatio = 1f, stiffness = 550f),
        visibilityThreshold = .0001f, label = "welcome press")
    val feedback = remember {
        RippleConfiguration(rippleAlpha = RippleAlpha(draggedAlpha = .16f, focusedAlpha = .12f,
            hoveredAlpha = .08f, pressedAlpha = 0f))
    }
    CompositionLocalProvider(LocalRippleConfiguration provides feedback) {
        Button(onClick = onClick, enabled = enabled, interactionSource = interaction, shape = CircleShape,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(tag).drawWithContent {
                scale(pressure.value) { this@drawWithContent.drawContent() }
            }.border(.8.dp, Brush.verticalGradient(listOf(Color.White.copy(.44f), Color.Transparent)), CircleShape),
            colors = ButtonDefaults.buttonColors(containerColor = fill,
                contentColor = foreground, disabledContainerColor = fill, disabledContentColor = foreground),
            content = content)
    }
}

@Composable
private fun WelcomeActions(step: Int, role: RabBrowserRole, accent: State<Color>, intro: State<Float>,
    depart: State<Float>, compact: Boolean, position: State<Float>, advance: () -> Unit, finish: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val available by remember(intro) { derivedStateOf { intro.value >= RabIntro.ActionsAvailable } }
    val actionsClock by intro.introWindow(RabIntro.ActionsStart, RabIntro.ActionsEnd)
    val ready by remember(position, step) {
        derivedStateOf { abs(position.value - step.toFloat()) <= RabIntro.StepTolerance }
    }
    Column(Modifier.widthIn(max = 370.dp).fillMaxWidth().blockWhen(!available).graphicsLayer {
        val ms = actionsClock
        val t = ease(ms, RabIntro.ActionsStart, RabIntro.ActionsEnd)
        alpha = ease(ms, RabIntro.ActionsStart, RabIntro.ActionsAvailable)
        translationY = (1f - t) * 22.dp.toPx() + ease(depart.value, 0f, .32f) * 12.dp.toPx()
    }, horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.padding(vertical = if (compact) 6.dp else 19.dp).size(48.dp, 6.dp)
            .semantics { contentDescription = "第 " + (step + 1) + " 步，共 3 步" }) {
            repeat(3) { i ->
                drawCircle(colors.onSurface.copy(.19f), size.height / 2f, Offset((8 + 16 * i).dp.toPx(), center.y))
            }
            // Stretch between stops, then let the trailing edge catch up.
            // This is reversible and uses the same progress as the compass.
            val pos = position.value
            val travel = sin(pos * 3.1415927f)
            val half = (3f + 4.5f * travel * travel).dp.toPx()
            val cursor = Offset((8f + 16f * pos).dp.toPx(), center.y)
            drawLine(accent.value, cursor - Offset(half, 0f), cursor + Offset(half, 0f),
                size.height, cap = StrokeCap.Round)
        }
        val canAsk = !role.isDefault && !role.unavailable
        val ask = step == 2 && canAsk
        val tag = when {
            step < 2 -> "welcome_next"
            ask -> "welcome_default"
            else -> "welcome_finish"
        }
        WelcomeButton(tag, accent.value, enabled = available && ready && !role.pending, onClick = {
            when {
                !available || !ready || role.pending -> Unit
                step < 2 -> advance()
                ask -> role.request()
                else -> finish()
            }
        }) {
            // The first two steps share one stationary label. On the last
            // turn the button follows the title, including a mid-turn Back.
            val actionPosition = remember(position) { derivedStateOf { position.value.coerceAtLeast(1f) } }
            WelcomeTextBand(step.coerceAtLeast(1), actionPosition, Modifier) { page ->
                val label = when {
                    page < 2 -> "继续"
                    canAsk -> "设为默认浏览器"
                    else -> "开始浏览"
                }
                Text(label, Modifier.fillMaxWidth().testTag("welcome_action_text"), fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            }
        }
        // Follow the same turn back immediately, without a delayed fade that
        // can keep appearing after an interrupted role request.
        val showLater by remember(position) { derivedStateOf { position.value > 1.64f } }
        Box(Modifier.fillMaxWidth().heightIn(min = if (compact) 48.dp else 56.dp), contentAlignment = Alignment.Center) {
            if (canAsk && (ask || showLater)) TextButton(onClick = { if (available && ready && !role.pending) finish() },
                enabled = available && ready && !role.pending,
                modifier = Modifier.blockWhen(!ask).graphicsLayer {
                    alpha = ease(position.value, 1.64f, 1.98f)
                }.testTag("welcome_later")) {
                Text("暂不设置，开始浏览", color = colors.onSurfaceVariant, fontSize = 15.sp)
            }
        }
    }
}

/** The ribbon traces the rim counterclockwise. Once the pointer is seated,
 * the north light belongs to the step indicator and travels with it. */
@Composable
private fun CompassDial(intro: State<Float>, position: State<Float>, tint: State<Color>) {
    val tiltClock by intro.introWindow(RabIntro.TiltStart, RabIntro.TiltEnd)
    val dialClock by intro.introWindow(RabIntro.DialStart, RabIntro.PulseEnd)
    val ticks = remember {
        Array(60) { i ->
            val a = i * 6.2831855f / 60f
            Offset(sin(a), cos(a))
        }
    }
    Box(Modifier.fillMaxSize().graphicsLayer {
        val flat = RabIntro.tilt(tiltClock)
        rotationX = RabIntro.Pitch * flat
        rotationZ = RabIntro.Roll * flat + position.value * 24f
    }.drawWithCache {
        val r = (size.minDimension * .458f).coerceAtLeast(1f)
        val ink = tint.value
        val glow = Brush.radialGradient(listOf(ink.copy(.27f), ink.copy(.095f), ink.copy(0f)), radius = r * 1.17f)
        val glass = Brush.linearGradient(listOf(Color.White.copy(.43f), ink.copy(.04f), Color.White.copy(.27f)))
        val rim = Brush.sweepGradient(listOf(ink.copy(.24f), Color.White.copy(.85f), ink.copy(.32f),
            Color.White.copy(.87f), ink.copy(.24f)))
        val stroke = Stroke(.85.dp.toPx(), cap = StrokeCap.Round)
        val reflection = Brush.sweepGradient(
            0f to Color.White, .025f to Color(0xFFB2F4FF), .105f to ink.copy(0f), 1f to ink.copy(0f),
        )
        val ridge = Stroke(1.55.dp.toPx(), cap = StrokeCap.Round)
        val origin = Offset(size.width * .5f - r, size.height * .5f - r)
        val bounds = Size(r * 2f, r * 2f)
        onDrawBehind {
            val ms = dialClock
            val reveal = ease(ms, RabIntro.DialStart, RabIntro.DialEnd)
            if (reveal <= 0f) return@onDrawBehind
            val sweep = RabIntro.sweep(ms)
            val light = ease(ms, RabIntro.LightStart, RabIntro.LightFull) *
                (1f - ease(ms, RabIntro.LightFade, RabIntro.Dock))
            val lock = ease(ms, RabIntro.LockStart, RabIntro.NeedleFade)
            val pulse = ease(ms, RabIntro.PulseStart, RabIntro.Dock) -
                ease(ms, RabIntro.Dock, RabIntro.PulseEnd)
            drawCircle(glow, r * 1.17f, alpha = reveal * (.83f + .17f * pulse))
            drawCircle(glass, r, alpha = reveal * .66f)
            drawArc(rim, 90f, -360f * sweep, false, origin, bounds, alpha = reveal, style = stroke)
            if (light > 0f) rotate(90f - 360f * sweep) {
                drawArc(reflection, 0f, 38f, false, origin, bounds, alpha = .94f * light, style = ridge)
            }
            ticks.forEachIndexed { i, vector ->
                val start = i / 60f
                val t = ease(sweep, start - .045f, start + .015f)
                if (t <= 0f) return@forEachIndexed
                // The edge catches light first. Each engraving rises briefly
                // behind the moving reflection, then settles to its resting depth.
                val glint = light * (1f - ease(sweep, start + .005f, start + .095f))
                val cardinal = i % 15 == 0
                val length = r * when {
                    cardinal -> .093f
                    i % 5 == 0 -> .064f
                    else -> .031f
                }
                val from = center + vector * (r - 3.dp.toPx())
                val opacity = if (cardinal) .86f else if (i % 5 == 0) .52f else .29f
                val intensity = opacity + (.94f - opacity) * glint
                drawLine(ink.copy(intensity * t * reveal), from, from - vector * (length * t * (1f + .38f * glint)),
                    strokeWidth = if (cardinal) 1.9.dp.toPx() else .9.dp.toPx(), cap = StrokeCap.Round)
            }
            val north = center - Offset(0f, r)
            drawCircle(ink.copy(.15f * lock), (8f + 6f * pulse).dp.toPx(), north)
            drawCircle(ink.copy(lock), (3.9f + .8f * pulse).dp.toPx(), north)
            drawCircle(Color.White.copy(.87f * lock), 1.35.dp.toPx(), north)
        }
    })
}
