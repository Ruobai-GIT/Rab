package dev.m0browser.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.m0browser.R

/** This layer remains mounted across all three steps. The dial, the pools of
 * light and the page indicator follow the same motion, including reversals. */
@Composable
internal fun RabWelcome(role: RabBrowserRole, rgb: Int, choose: (Int) -> Unit, customize: () -> Unit,
    closing: Boolean, finish: () -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    var arrived by rememberSaveable { mutableStateOf(false) }
    val intro = remember { Animatable(if (arrived) 1f else 0f) }
    LaunchedEffect(Unit) {
        arrived = true
        intro.animateTo(1f, tween(860, easing = LinearEasing))
    }
    val depart = animateFloatAsState(if (closing) 1f else 0f, tween(340, easing = SafariMotion.edit), label = "enter browser")
    val position = animateFloatAsState(step.toFloat(), tween(465, easing = SafariMotion.travel), label = "compass position")
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .4f
    val accent = animateColorAsState(colors.primary, tween(320, easing = SafariMotion.settle), label = "welcome tint")
    val sky = if (dark) Color(0xFF101018) else Color(0xFFF9F9FF)
    fun back() { if (step > 0) step-- else finish() }
    BackHandler { if (!closing) back() }
    BoxWithConstraints(Modifier.fillMaxSize().blockWhen(closing).background(colors.background)
        .testTag("welcome").semantics { paneTitle = "欢迎使用 Rab" }) {
        val wide = maxWidth >= 620.dp && maxWidth > maxHeight * 1.18f
        val compact = maxHeight < 680.dp
        val hero = when {
            wide -> minOf(maxHeight * .50f, maxWidth * .31f, 244.dp)
            maxHeight < 570.dp -> 106.dp
            compact -> 144.dp
            maxHeight < 760.dp -> 172.dp
            else -> 220.dp
        }
        Canvas(Modifier.matchParentSize()) {
            val t = SafariMotion.smooth(intro.value / .73f)
            val journey = position.value / 2f
            val w = size.width
            val h = size.height
            drawRect(sky, alpha = t)
            val strength = if (dark) .21f else .19f
            val wash = accent.value
            val r = maxOf(w * .92f, h * .52f)
            fun pool(x: Float, y: Float, color: Color, opacity: Float) {
                val center = Offset(x * w, y * h)
                drawCircle(Brush.radialGradient(listOf(color.copy(opacity * t), color.copy(0f)), center, r), r, center)
            }
            pool(.06f + .86f * journey, .12f + .13f * journey, wash, strength)
            pool(.96f - .84f * journey, .51f - .18f * journey, Color(0xFF75CEFF), strength * .78f)
            pool(.17f + .63f * journey, .88f, wash, strength * .52f)
        }
        val safe = Modifier.align(Alignment.Center).windowInsetsPadding(WindowInsets.safeDrawing)
            .widthIn(max = if (wide) 902.dp else 510.dp).fillMaxSize()
            .padding(horizontal = if (wide) 28.dp else 21.dp).graphicsLayer {
                translationY = -depart.value * 22.dp.toPx()
            }
        // Keep the last button in one spot. A quick second tap on Next must
        // never launch a system role prompt while its new label is fading in.
        val controls: @Composable () -> Unit = {
            WelcomeActions(step, role, accent, intro.asState(), depart, compact, position,
                advance = { if (step < 2) step++ }, finish = finish)
        }
        val body: @Composable () -> Unit = {
            WelcomeBody(step, compact, rgb, choose, customize, intro.asState(), role)
        }
        if (wide) {
            Row(safe, verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                Box(Modifier.weight(.42f).fillMaxHeight()) {
                    WelcomeLogo(hero, intro.asState(), position, depart, accent, Modifier.align(Alignment.Center))
                    WelcomeNavigation(step, intro.asState(), ::back, finish, Modifier.align(Alignment.TopCenter))
                }
                Column(Modifier.weight(.58f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        body()
                    }
                    controls()
                }
            }
        } else {
            Column(safe, horizontalAlignment = Alignment.CenterHorizontally) {
                WelcomeNavigation(step, intro.asState(), ::back, finish)
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    WelcomeLogo(hero, intro.asState(), position, depart, accent)
                    body()
                }
                controls()
            }
        }
    }
}

@Composable
private fun WelcomeNavigation(step: Int, intro: State<Float>, back: () -> Unit, finish: () -> Unit,
    modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.fillMaxWidth().heightIn(min = 52.dp).graphicsLayer {
        alpha = SafariMotion.smooth((intro.value - .12f) / .42f)
    }) {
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
    Box(modifier.size(hero).graphicsLayer {
        val p = SafariMotion.travel.transform((intro.value / .87f).coerceIn(0f, 1f))
        translationY = (1f - p) * size.height * .54f
        scaleX = (1f - .22f * (1f - p) - .22f * depart.value) *
            (1f - .12f * (1f - kotlin.math.abs(position.value - 1f)))
        scaleY = scaleX
    }, contentAlignment = Alignment.Center) {
        CompassDial(intro, position, accent)
        val tile = RoundedCornerShape(27)
        Box(Modifier.fillMaxSize(.56f).shadow(17.dp, tile, clip = false,
            ambientColor = accent.value, spotColor = accent.value).clip(tile).testTag("welcome_logo")) {
            // The source is an opaque square with a black matte. Crop in the view only.
            Image(painterResource(R.drawable.rab_logo), null, Modifier.fillMaxSize().graphicsLayer {
                scaleX = 1.19f
                scaleY = scaleX
            })
            Box(Modifier.matchParentSize().border(1.dp, Color.White.copy(.76f), tile))
        }
    }
}

@Composable
private fun WelcomeBody(step: Int, compact: Boolean, rgb: Int, choose: (Int) -> Unit, customize: () -> Unit,
    intro: State<Float>, role: RabBrowserRole) {
    val colors = MaterialTheme.colorScheme
    AnimatedContent(step, modifier = Modifier.fillMaxWidth().graphicsLayer {
        val reveal = SafariMotion.smooth((intro.value - .19f) / .53f)
        alpha = reveal
        translationY = (1f - reveal) * 26.dp.toPx()
    }, contentAlignment = Alignment.TopCenter, transitionSpec = {
        val sign = if (targetState > initialState) 1 else -1
        val arrival = slideInHorizontally(tween(400, 45, SafariMotion.settle)) { it * sign / 5 } +
            fadeIn(tween(245, delayMillis = 100))
        val departure = slideOutHorizontally(tween(220, easing = SafariMotion.edit)) { -it * sign / 6 } +
            fadeOut(tween(145))
        (arrival togetherWith departure).using(SizeTransform(clip = false) { _, _ ->
            tween(465, easing = SafariMotion.travel)
        })
    }, label = "welcome page") { target ->
        Column(Modifier.fillMaxWidth().blockWhen(target != step).padding(vertical = if (compact) 5.dp else 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            val title = when (target) {
                0 -> "欢迎使用 Rab"
                1 -> "选择主题色"
                else -> if (role.isDefault) "一切就绪" else "用 Rab 打开链接"
            }
            Text(title, Modifier.testTag("welcome_title").semantics { heading(); liveRegion = LiveRegionMode.Polite },
                color = colors.onBackground, fontSize = if (compact) 26.sp else 32.sp, lineHeight = if (compact) 32.sp else 40.sp,
                letterSpacing = (-.7).sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            val subtitle = when (target) {
                0 -> "轻点地址栏，开始探索。\n双指捏拢，查看所有标签页。"
                1 -> "以后也可以在“更多”里更改。"
                else -> when {
                    role.isDefault -> "Rab 已是你的默认浏览器。"
                    role.unavailable -> "请在系统设置的默认应用中选择 Rab，\n也可以稍后再设置。"
                    else -> "设为默认后，其他应用中的网页链接\n会在 Rab 中打开。"
                }
            }
            Text(subtitle, modifier = Modifier.padding(horizontal = 6.dp, vertical = if (compact) 5.dp else 12.dp),
                color = colors.onSurfaceVariant, fontSize = 16.sp, lineHeight = 24.sp, textAlign = TextAlign.Center)
            if (target == 1) RabPalette(rgb, choose, customize, Modifier.widthIn(max = 382.dp).padding(top = if (compact) 2.dp else 10.dp)
                .rabGlass(RoundedCornerShape(27.dp), 4.dp, blurred = true),
                revealCustomSelection = target == step && !transition.isRunning)
        }
    }
}

@Composable
private fun WelcomeActions(step: Int, role: RabBrowserRole, accent: State<Color>, intro: State<Float>,
    depart: State<Float>, compact: Boolean, position: State<Float>, advance: () -> Unit, finish: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.widthIn(max = 370.dp).fillMaxWidth().graphicsLayer {
        val t = SafariMotion.smooth((intro.value - .32f) / .55f)
        alpha = t
        translationY = (1f - t) * 22.dp.toPx() + depart.value * 46.dp.toPx()
    }, horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.padding(vertical = if (compact) 6.dp else 19.dp).size(48.dp, 6.dp)
            .semantics { contentDescription = "第 " + (step + 1) + " 步，共 3 步" }) {
            repeat(3) { i ->
                drawCircle(colors.onSurface.copy(.19f), size.height / 2f, Offset((8 + 16 * i).dp.toPx(), center.y))
            }
            val cursor = Offset((8f + 16f * position.value).dp.toPx(), center.y)
            drawLine(accent.value, cursor - Offset(3.dp.toPx(), 0f), cursor + Offset(3.dp.toPx(), 0f),
                size.height, cap = StrokeCap.Round)
        }
        val ask = step == 2 && !role.isDefault && !role.unavailable
        val action = when {
            step == 0 -> "继续"
            step == 1 -> "下一步"
            ask -> "设为默认浏览器"
            else -> "开始浏览"
        }
        val tag = when {
            step < 2 -> "welcome_next"
            ask -> "welcome_default"
            else -> "welcome_finish"
        }
        Button(onClick = {
            when {
                position.value != step.toFloat() || intro.value < .5f -> Unit
                step < 2 -> advance()
                ask -> role.request()
                else -> finish()
            }
        }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(tag)
            .border(.8.dp, Brush.verticalGradient(listOf(Color.White.copy(.44f), Color.Transparent)), CircleShape),
            enabled = !role.pending, shape = CircleShape,
            colors = ButtonDefaults.buttonColors(containerColor = accent.value)) {
            AnimatedContent(action, transitionSpec = { fadeIn(tween(155, 75)) togetherWith fadeOut(tween(95)) },
                label = "welcome action") { text ->
                Text(text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            }
        }
        val later = animateFloatAsState(if (ask) 1f else 0f,
            tween(if (ask) 190 else 110, delayMillis = if (ask) 115 else 0), label = "skip default browser")
        Box(Modifier.fillMaxWidth().heightIn(min = if (compact) 48.dp else 56.dp), contentAlignment = Alignment.Center) {
            if (ask || later.value > 0f) TextButton(onClick = finish, enabled = !role.pending,
                modifier = Modifier.blockWhen(!ask).graphicsLayer { alpha = later.value }.testTag("welcome_later")) {
                Text("暂不设置，开始浏览", color = colors.onSurfaceVariant, fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun CompassDial(intro: State<Float>, position: State<Float>, tint: State<Color>) {
    Canvas(Modifier.fillMaxSize()) {
        val r = size.minDimension * .458f
        val color = tint.value
        val t = SafariMotion.smooth((intro.value - .04f) / .80f)
        drawCircle(Brush.radialGradient(listOf(color.copy(.29f * t), Color.Transparent), radius = r * 1.22f), r * 1.22f)
        drawCircle(color.copy(.21f * t), radius = r, style = Stroke(.85.dp.toPx()))
        rotate(-54f * (1f - t) + position.value * 90f) {
            repeat(48) { index ->
                val major = index % 12 == 0
                val length = r * (if (major) .093f else if (index % 3 == 0) .065f else .032f)
                rotate(index * 7.5f) {
                    val start = center - Offset(0f, r - 3.dp.toPx())
                    drawLine(color.copy((if (major) .95f else .34f) * t), start, start + Offset(0f, length),
                        strokeWidth = if (major) 2.dp.toPx() else 1.dp.toPx(), cap = StrokeCap.Round)
                }
            }
            val north = center - Offset(0f, r)
            drawCircle(color.copy(.12f * t), 9.dp.toPx(), north)
            drawCircle(color.copy(t), 4.dp.toPx(), north)
        }
    }
}
