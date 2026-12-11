package com.example.metronome

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndSelectAll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

// ---------------------------------------------------------------- 配色
private val BgColor = Color(0xFF0E0F12)
private val CardColor = Color(0xFF1A1C22)
private val AccentColor = Color(0xFFFFC23C)
private val TextDim = Color(0xFF8A8F9A)

// ---------------------------------------------------------------- 启动画面
/** 启动画面停留时长（毫秒），之后开始淡出。 */
private const val SPLASH_HOLD_MS = 800L
/** 淡出时长（毫秒）。 */
private const val SPLASH_FADE_MS = 450

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 练琴时一直亮屏
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MetronomeTheme {
                MetronomeApp()
            }
        }
    }
}

@Composable
fun MetronomeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = AccentColor,
            background = BgColor,
            surface = CardColor,
            onBackground = Color.White,
            onSurface = Color.White
        ),
        content = content
    )
}

/** 拍号选项：n 为每小节拍数，label 为显示文本，secondary 为次强拍位置（-1 表示无）。 */
private data class Meter(val beats: Int, val label: String, val secondary: Int = -1)

private val Meters = listOf(
    Meter(2, "2/4"),
    Meter(3, "3/4"),
    Meter(4, "4/4"),
    Meter(6, "6/8", secondary = 3)
)

@Composable
fun MetronomeApp() {
    var splashVisible by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        delay(SPLASH_HOLD_MS)
        splashVisible = false
    }

    Box(Modifier.fillMaxSize().background(BgColor)) {
        MetronomeScreen()

        // 启动画面：停留 SPLASH_HOLD_MS 后淡出，露出主界面。
        // 上层盖着，期间吞掉点击，避免淡出过程中误触到下面的按钮。
        AnimatedVisibility(
            visible = splashVisible,
            enter = EnterTransition.None,
            exit = fadeOut(tween(SPLASH_FADE_MS, easing = LinearEasing))
        ) {
            SplashWallpaper()
        }
    }
}

/**
 * 启动画面的占位层。目前是纯白，之后换成壁纸图：
 * 把 background 换成 Image(painterResource(R.drawable.splash), contentScale = ContentScale.Crop) 即可。
 */
@Composable
private fun SplashWallpaper() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {}
    )
}

@Composable
fun MetronomeScreen() {
    val engine = remember { MetronomeEngine() }

    var bpm by remember { mutableStateOf(120) }
    var beatsPerBar by remember { mutableStateOf(4) }
    var secondaryBeat by remember { mutableStateOf(-1) }
    var running by remember { mutableStateOf(false) }
    var currentBeat by remember { mutableStateOf(-1) }

    // ---- BPM 直接输入
    var editing by remember { mutableStateOf(false) }
    val bpmInput = rememberTextFieldState("")
    var inputHadFocus by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    // 只收数字，最多 3 位
    val digitsOnly = remember {
        InputTransformation {
            val src = asCharSequence().toString()
            for (i in src.length - 1 downTo 0) {
                if (!src[i].isDigit()) replace(i, i + 1, "")
            }
        }.maxLengthTrim(3)
    }

    fun beginEdit() {
        inputHadFocus = false
        bpmInput.setTextAndSelectAll(bpm.toString())   // 全选，直接打字即覆盖
        editing = true
    }

    fun cancelEdit() {
        editing = false
        keyboard?.hide()
    }

    fun commitBpm() {
        if (!editing) return
        bpmInput.text.toString().toIntOrNull()?.let { bpm = it.coerceIn(30, 250) }
        editing = false
        keyboard?.hide()
    }

    DisposableEffect(Unit) {
        engine.onBeat = { beat ->
            currentBeat = beat
        }
        onDispose {
            engine.onBeat = null
            engine.stop()
        }
    }

    LaunchedEffect(bpm) { engine.bpm = bpm }
    LaunchedEffect(beatsPerBar) { engine.beatsPerBar = beatsPerBar }
    LaunchedEffect(secondaryBeat) { engine.secondaryBeat = secondaryBeat }

    // 进入编辑态后自动弹键盘并把焦点交给输入框
    LaunchedEffect(editing) {
        if (editing) {
            focusRequester.requestFocus()
            keyboard?.show()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgColor)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                if (editing) commitBpm()          // 点空白处收起键盘并生效
            }
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "节拍器",
            color = TextDim,
            fontSize = 13.sp,
            letterSpacing = 6.sp
        )

        Spacer(Modifier.height(28.dp))

        // ---------------- BPM
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxWidth()
        ) {
            StepButton(
                label = "−",
                enabled = !editing,
                onStep = { bpm = (bpm - 1).coerceIn(30, 250) }
            )

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .padding(horizontal = 8.dp)
                    .then(if (editing) Modifier else Modifier.clickable { beginEdit() })
            ) {
                if (editing) {
                    BasicTextField(
                        state = bpmInput,
                        modifier = Modifier
                            .widthIn(min = 190.dp)
                            .focusRequester(focusRequester)
                            .onFocusChanged { state ->
                                if (state.isFocused) {
                                    inputHadFocus = true
                                } else if (inputHadFocus) {
                                    inputHadFocus = false
                                    commitBpm()
                                }
                            },
                        textStyle = TextStyle(
                            fontSize = 96.sp,
                            fontWeight = FontWeight.Bold,
                            color = AccentColor,
                            textAlign = TextAlign.Center
                        ),
                        inputTransformation = digitsOnly,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done
                        ),
                        onKeyboardAction = KeyboardActionHandler { commitBpm() },
                        lineLimits = TextFieldLineLimits.SingleLine,
                        cursorBrush = SolidColor(AccentColor)
                    )
                } else {
                    Text(
                        text = bpm.toString(),
                        fontSize = 96.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (running) AccentColor else Color.White
                    )
                }
                Text(
                    text = if (editing) "输入 30 – 250" else tempoName(bpm),
                    color = TextDim,
                    fontSize = 14.sp
                )
                if (editing) {
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        EditChip(text = "取消", bg = CardColor, fg = TextDim) { cancelEdit() }
                        EditChip(text = "确定", bg = AccentColor, fg = Color.Black) { commitBpm() }
                    }
                }
            }

            StepButton(
                label = "+",
                enabled = !editing,
                onStep = { bpm = (bpm + 1).coerceIn(30, 250) }
            )
        }

        Spacer(Modifier.height(24.dp))

        // ---------------- 拍号
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Meters.forEach { meter ->
                val selected = beatsPerBar == meter.beats
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (selected) AccentColor else CardColor)
                        .clickable {
                            if (editing) commitBpm()
                            beatsPerBar = meter.beats
                            secondaryBeat = meter.secondary
                            currentBeat = -1
                            // 直接同步到引擎，不等 LaunchedEffect 下一帧
                            engine.beatsPerBar = meter.beats
                            engine.secondaryBeat = meter.secondary
                        }
                        .padding(horizontal = 18.dp, vertical = 12.dp)
                ) {
                    Text(
                        text = meter.label,
                        color = if (selected) Color.Black else TextDim,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        fontSize = 16.sp
                    )
                }
            }
        }

        Spacer(Modifier.height(28.dp))

        // ---------------- 拍点指示
        // 首拍常驻黄色（不响时半透明）；次强拍用同色但更淡、略小，一眼能分出三档轻重
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(beatsPerBar) { index ->
                val isFirst = index == 0
                val isSecondary = secondaryBeat >= 0 && index == secondaryBeat
                val active = running && currentBeat == index
                val color = when {
                    isFirst && active -> AccentColor
                    isFirst -> AccentColor.copy(alpha = 0.35f)
                    isSecondary && active -> AccentColor.copy(alpha = 0.85f)
                    isSecondary -> AccentColor.copy(alpha = 0.55f)
                    active -> Color.White
                    else -> CardColor
                }
                Box(
                    modifier = Modifier
                        .size(
                            when {
                                isFirst -> 24.dp
                                isSecondary -> 20.dp
                                else -> 16.dp
                            }
                        )
                        .clip(CircleShape)
                        .background(color)
                )
            }
        }

        Spacer(Modifier.weight(1f))

        // ---------------- 开始 / 停止
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(104.dp)
                .clip(RoundedCornerShape(28.dp))
                .background(if (running) AccentColor else CardColor)
                .clickable {
                    if (editing) commitBpm()
                    if (running) {
                        engine.stop()
                        running = false
                        currentBeat = -1
                    } else {
                        engine.bpm = bpm
                        engine.beatsPerBar = beatsPerBar
                        engine.secondaryBeat = secondaryBeat
                        engine.start()
                        running = true
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (running) "停止" else "开始",
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = if (running) Color.Black else Color.White
            )
        }

        Spacer(Modifier.height(8.dp))
    }
}

/**
 * ±1 按钮：单击加一，按住 420ms 后每 70ms 连续加减。
 */
@Composable
private fun StepButton(label: String, enabled: Boolean = true, onStep: () -> Unit) {
    var pressing by remember { mutableStateOf(0) }

    LaunchedEffect(pressing, enabled) {
        if (enabled && pressing > 0) {
            onStep()
            delay(420)
            while (true) {
                onStep()
                delay(70)
            }
        }
    }

    Box(
        modifier = Modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(if (enabled) CardColor else CardColor.copy(alpha = 0.35f))
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onPress = {
                        pressing++
                        tryAwaitRelease()
                        pressing--
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 28.sp,
            color = if (enabled) Color.White else TextDim.copy(alpha = 0.5f)
        )
    }
}

/**
 * 编辑态的小按钮（取消 / 确定）。
 */
@Composable
private fun EditChip(text: String, bg: Color, fg: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .clickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 9.dp)
    ) {
        Text(text = text, color = fg, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

/** BPM 对应的意大利语速度术语。 */
private fun tempoName(bpm: Int): String = when {
    bpm < 40 -> "Grave  庄板"
    bpm < 60 -> "Largo  广板"
    bpm < 66 -> "Larghetto  小广板"
    bpm < 76 -> "Adagio  柔板"
    bpm < 108 -> "Andante  行板"
    bpm < 120 -> "Moderato  中板"
    bpm < 156 -> "Allegro  快板"
    bpm < 176 -> "Vivace  活板"
    bpm < 200 -> "Presto  急板"
    else -> "Prestissimo  最急板"
}
