package io.github.wxmyyds.coldfront.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.wxmyyds.coldfront.R
import io.github.wxmyyds.coldfront.domain.LightEffect
import io.github.wxmyyds.coldfront.domain.RGBConfig
import io.github.wxmyyds.coldfront.domain.RgbWriteStatus
import io.github.wxmyyds.coldfront.ui.component.AnimatedRowIcon
import io.github.wxmyyds.coldfront.ui.component.RowIcon
import io.github.wxmyyds.coldfront.ui.component.PageScaffold
import io.github.wxmyyds.coldfront.ui.component.SegmentedContainer
import io.github.wxmyyds.coldfront.ui.component.SegmentedDropdownRow
import io.github.wxmyyds.coldfront.ui.component.SegmentedGroup
import io.github.wxmyyds.coldfront.ui.i18n.AppStrings
import io.github.wxmyyds.coldfront.ui.i18n.LocalStrings
import io.github.wxmyyds.coldfront.ui.theme.EmphasizedTypography
import io.github.wxmyyds.coldfront.ui.theme.optionContainerColor

/** LED 预览关闭时使用的背景色。 */
private val PreviewLedOff = Color(0xFF101418)
private val FullColorBreathPalette = listOf(
    Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta,
)
private val RainbowPalette = List(7) { index -> Color.hsv((index % 6) * 60f, 0.9f, 1f) }

/** RGB 灯效页：初始配置来自设备回读；选择灯效后立即下发。颜色通过预设或 RGB 滑条编辑为草稿，再显式应用。 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
fun RGBControlScreen(vm: CoolerViewModel, isPageActive: Boolean, onConnect: () -> Unit = {}) {
    val strings = LocalStrings.current
    val state by vm.rgbDeviceState.collectAsStateWithLifecycle()
    val writeState by vm.rgbWriteState.collectAsStateWithLifecycle()
    var resumed by remember(vm) { mutableStateOf(false) }
    LifecycleResumeEffect(vm) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }

    // 草稿独立于设备回读；渲染前校验设备地址和会话，避免恢复旧草稿。
    var savedEditor by rememberSaveable(stateSaver = RgbEditorSaver) {
        mutableStateOf(RgbEditorState.fromDevice(state))
    }
    val editor = savedEditor.receive(state, writeState)
    val draftConfig = editor.config
    val effect = draftConfig.effect
    val r = draftConfig.red
    val g = draftConfig.green
    val b = draftConfig.blue
    val currentWrite = editor.currentWrite(writeState)
    val currentWriteStatus = currentWrite?.status
    val applied = currentWriteStatus == RgbWriteStatus.SENT &&
        currentWrite.requestId == editor.explicitApplyRequestId

    LaunchedEffect(state, writeState) {
        savedEditor = savedEditor.receive(state, writeState)
    }
    val sendConfig: (RGBConfig, Boolean) -> Unit = { config, explicitApply ->
        savedEditor = editor.edit(config)
        vm.setRGB(config)
        // setRGB 会同步发布 WRITING；成功仍以 GATT 完成为准。
        vm.rgbWriteState.value?.takeIf { it.config == config }?.let {
            savedEditor = savedEditor.submit(it, explicitApply)
        }
    }

    val contentScrollState = rememberScrollState()

    PageScaffold(title = strings.rgbTitle) { inner ->
        if (!state.isConnected) {
            // 未连接时保持与 Home 相同的空状态布局。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(inner)
                    .padding(horizontal = 24.dp)
                    .verticalScroll(contentScrollState)
                    .padding(vertical = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                NotConnectedContent(strings, onConnect)
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(inner)
                    .verticalScroll(contentScrollState)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {

                // 编辑器使用自己的草稿，设备灯效未知时页面仍可操作；这里只显示提示。
                if (state.deviceType?.supportsRgb != false && state.rgb == null) {
                    SyncingNotice(strings)
                }

                when {
                    state.deviceType?.supportsRgb == false -> NotSupportedCard(strings)
                    else -> {
                        // ── 动态预览卡 ──
                        // extraLarge(28dp) 是全应用唯一的强调形状（战术 1：故意打破周围形状语言），
                        // 其余卡片走默认 medium(12dp)、列表行 large(16dp)，不再出现第三种圆角。
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.extraLarge,
                            colors = CardDefaults.cardColors(
                                containerColor = optionContainerColor(MaterialTheme.colorScheme),
                                contentColor = MaterialTheme.colorScheme.onSurface,
                            ),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CoolerArt(
                                        state.deviceType,
                                        modifier = Modifier.size(64.dp),
                                        iconTint = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Spacer(Modifier.width(16.dp))
                                    Text(
                                        effectLabel(effect, strings),
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                LightPreview(
                                    effect,
                                    r,
                                    g,
                                    b,
                                    Modifier.fillMaxWidth().height(112.dp),
                                    active = isRgbPreviewActive(isPageActive, resumed),
                                )
                            }
                        }

                        // ── 灯效选择(即点即发) ──
                        // 选「呼吸」时沿用当前的呼吸变体；从别的灯效切过来默认全彩。
                        val breathVariant =
                            if (effect == LightEffect.BREATH_SINGLE) LightEffect.BREATH_SINGLE
                            else LightEffect.BREATH_FULLCOLOR
                        val applyEffect: (LightEffect) -> Unit = { e ->
                            sendConfig(draftConfig.copy(effect = e), false)
                        }
                        SegmentedGroup {
                            item(key = "effect") {
                                SegmentedDropdownRow(
                                    title = strings.rgbEffect,
                                    options = LightEffect.selectable,
                                    // 呼吸灯共用一个入口，具体变体由下一行选择。
                                    selected = effect.uiEffect,
                                    onSelect = { e ->
                                        applyEffect(
                                            if (e == LightEffect.BREATH_FULLCOLOR) breathVariant else e
                                        )
                                    },
                                    optionLabel = { effectLabel(it, strings) },
                                    leadingContent = { AnimatedRowIcon(effectIcon(effect)) },
                                )
                            }
                            // 单色呼吸带颜色字节；全彩呼吸不带颜色字节。
                            animatedItem(
                                key = "breathMode",
                                visible = effect.uiEffect == LightEffect.BREATH_FULLCOLOR,
                            ) {
                                SegmentedDropdownRow(
                                    title = strings.rgbBreathMode,
                                    options = listOf(
                                        LightEffect.BREATH_SINGLE,
                                        LightEffect.BREATH_FULLCOLOR,
                                    ),
                                    selected = effect,
                                    onSelect = applyEffect,
                                    optionLabel = {
                                        if (it == LightEffect.BREATH_SINGLE) strings.rgbBreathSingle
                                        else strings.rgbBreathFull
                                    },
                                )
                            }
                        }
                        // 只有单色呼吸和常亮使用颜色字节，其他灯效按协议置零。
                        if (effect == LightEffect.BREATH_SINGLE || effect == LightEffect.ALWAYS_BRIGHT) {
                            SegmentedGroup(title = strings.rgbPalette) {
                                item(key = "palette") {
                                    SegmentedContainer {
                                        PaletteRow(r, g, b) { pr, pg, pb ->
                                            savedEditor = editor.edit(draftConfig.copy(red = pr, green = pg, blue = pb))
                                        }
                                    }
                                }
                            }

                            SegmentedGroup(title = strings.rgbCustomColor) {
                                item(key = "sliders") {
                                    SegmentedContainer {
                                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                            ColorSlider(strings.rgbRed, r, Color.Red) {
                                                savedEditor = editor.edit(draftConfig.copy(red = it))
                                            }
                                            ColorSlider(strings.rgbGreen, g, Color.Green) {
                                                savedEditor = editor.edit(draftConfig.copy(green = it))
                                            }
                                            ColorSlider(strings.rgbBlue, b, Color.Blue) {
                                                savedEditor = editor.edit(draftConfig.copy(blue = it))
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // 仍保留写入失败后的重试入口。
                        Button(
                            onClick = { sendConfig(draftConfig, true) },
                            enabled = currentWriteStatus != RgbWriteStatus.WRITING,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                        ) {
                            when (currentWriteStatus) {
                                RgbWriteStatus.WRITING -> Text(strings.rgbWriting)
                                RgbWriteStatus.SENT -> {
                                    if (applied) {
                                        Icon(painterResource(R.drawable.ms_check_fill1_24), contentDescription = null)
                                        Spacer(Modifier.width(8.dp))
                                    }
                                    Text(strings.rgbSent)
                                }
                                RgbWriteStatus.FAILED -> Text(strings.rgbWriteFailed)
                                null -> Text(strings.rgbApply)
                            }
                        }
                }
            }
        }
        }
    }
}

private val RgbEditorSaver = listSaver<RgbEditorState, Any>(
    save = {
        listOf(
            it.address.orEmpty(), it.sessionId, it.connected, it.config.effect.name,
            it.config.red, it.config.green, it.config.blue, it.dirty,
            it.submittedRequestId ?: -1L, it.explicitApplyRequestId ?: -1L,
        )
    },
    restore = {
        RgbEditorState(
            address = (it[0] as String).ifEmpty { null },
            sessionId = it[1] as Long,
            connected = it[2] as Boolean,
            // 从已存名称解析枚举；未知值回退，避免旧草稿恢复时崩溃。
            config = RGBConfig(
                LightEffect.entries.firstOrNull { e -> e.name == it[3] } ?: LightEffect.ALWAYS_BRIGHT,
                it[4] as Int, it[5] as Int, it[6] as Int,
            ),
            dirty = it[7] as Boolean,
            submittedRequestId = (it[8] as Long).takeIf { id -> id >= 0 },
            explicitApplyRequestId = (it[9] as Long).takeIf { id -> id >= 0 },
        )
    },
)

// ───────────────────────── 动态预览 ─────────────────────────

@Composable
private fun LightPreview(
    effect: LightEffect,
    r: Int,
    g: Int,
    b: Int,
    modifier: Modifier = Modifier,
    active: Boolean,
) {
    val color = Color(r / 255f, g / 255f, b / 255f)
    val breathAlpha = if (active && (effect == LightEffect.BREATH_SINGLE || effect == LightEffect.BREATH_FULLCOLOR)) {
        rememberInfiniteTransition(label = "light-breath").animateFloat(
            initialValue = 0.15f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Reverse),
            label = "breath",
        )
    } else null
    val hueShift = if (active && effect == LightEffect.COLORFUL) {
        rememberInfiniteTransition(label = "light-hue").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(6000, easing = LinearEasing), RepeatMode.Restart),
            label = "hue",
        )
    } else null

    Spacer(modifier.clip(MaterialTheme.shapes.large).drawWithCache {
        if (size.width <= 0f || size.height <= 0f) return@drawWithCache onDrawBehind {}
        when (effect) {
            LightEffect.OFF -> onDrawBehind { drawRect(PreviewLedOff) }
            LightEffect.COLORFUL -> {
                // Scroll a repeating shader instead of constructing a new gradient each frame.
                val cycleWidth = size.width * (8f / 7f)
                val rainbow = Brush.horizontalGradient(RainbowPalette, endX = cycleWidth, tileMode = TileMode.Repeated)
                onDrawBehind {
                    val shift = (hueShift?.value ?: 0f) * cycleWidth
                    translate(left = -shift) { drawRect(rainbow, topLeft = Offset(shift, 0f), size = size) }
                }
            }
            LightEffect.BREATH_FULLCOLOR -> {
                val rainbow = Brush.horizontalGradient(FullColorBreathPalette)
                onDrawBehind { drawRect(rainbow, alpha = breathAlpha?.value ?: 1f) }
            }
            LightEffect.BREATH_SINGLE, LightEffect.ALWAYS_BRIGHT -> {
                val center = Offset(size.width / 2f, size.height / 2f)
                val radius = size.minDimension * 0.7f
                val glow = Brush.radialGradient(
                    colors = listOf(color.copy(alpha = 0.9f), color.copy(alpha = 0f)),
                    center = center,
                    radius = radius,
                )
                onDrawBehind {
                    val alpha = breathAlpha?.value ?: 1f
                    if (effect == LightEffect.BREATH_SINGLE) drawRect(PreviewLedOff)
                    drawRect(color, alpha = alpha)
                    drawCircle(brush = glow, radius = radius, center = center, alpha = alpha * alpha)
                }
            }
        }
    })
}

// ───────────────────────── 灯效选择 ─────────────────────────

/** 灯效图标资源：行首跟着当前灯效走，菜单里不重复放图标。 */
private fun effectIcon(e: LightEffect): Int = when (e) {
    LightEffect.ALWAYS_BRIGHT -> R.drawable.materialsymbols_ic_light_mode_rounded_filled
    // 合并后的「呼吸」（包括设备回报的单色呼吸）统一用波纹图标
    LightEffect.BREATH_FULLCOLOR, LightEffect.BREATH_SINGLE -> R.drawable.materialsymbols_ic_waves_rounded_filled
    LightEffect.COLORFUL -> R.drawable.materialsymbols_ic_animation_rounded_filled
    LightEffect.OFF -> R.drawable.materialsymbols_ic_ac_unit_rounded_filled
}

private fun effectLabel(effect: LightEffect, strings: AppStrings): String = when (effect.uiEffect) {
    LightEffect.ALWAYS_BRIGHT -> strings.rgbEffectAlwaysOn
    LightEffect.BREATH_FULLCOLOR, LightEffect.BREATH_SINGLE -> strings.rgbEffectBreathing
    LightEffect.COLORFUL -> strings.rgbEffectColorful
    LightEffect.OFF -> strings.rgbEffectOff
}

// ───────────────────────── 颜色选择 ─────────────────────────

private data class PresetColor(val label: (AppStrings) -> String, val color: Color)

private val PRESETS = listOf(
    PresetColor(AppStrings::presetWhite, Color(0xFFFFFFFF)),
    PresetColor(AppStrings::presetRed, Color(0xFFFF3B30)),
    PresetColor(AppStrings::presetOrange, Color(0xFFFF9500)),
    PresetColor(AppStrings::presetYellow, Color(0xFFFFD60A)),
    PresetColor(AppStrings::presetGreen, Color(0xFF30D158)),
    PresetColor(AppStrings::presetCyan, Color(0xFF64D2FF)),
    PresetColor(AppStrings::presetBlue, Color(0xFF0A84FF)),
    PresetColor(AppStrings::presetPurple, Color(0xFFBF5AF2)),
    PresetColor(AppStrings::presetPink, Color(0xFFFF375F)),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PaletteRow(r: Int, g: Int, b: Int, onPick: (Int, Int, Int) -> Unit) {
    val strings = LocalStrings.current
    val current = Color(r / 255f, g / 255f, b / 255f).toArgb()
    // 9 个色块横排会超出手机宽度被挤扇（旧写法 9×38dp + 8×10dp = 422dp），改 FlowRow 自动折行；
    // minimumInteractiveComponentSize() 把触控目标撑到 48dp（视觉仍 40dp），
    // selectable 给出 Role.RadioButton 与选中态语义 + 状态层，替掉裸 clickable。
    FlowRow(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PRESETS.forEach { preset ->
            val selected = preset.color.toArgb() == current
            val label = preset.label(strings)
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(preset.color)
                    .border(
                        width = if (selected) 3.dp else 1.dp,
                        color = if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outlineVariant,
                        shape = CircleShape,
                    )
                    .selectable(
                        selected = selected,
                        role = Role.RadioButton,
                        onClick = {
                            onPick(
                                (preset.color.red * 255).toInt(),
                                (preset.color.green * 255).toInt(),
                                (preset.color.blue * 255).toInt(),
                            )
                        },
                    )
                    .semantics { contentDescription = label },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ColorSlider(label: String, value: Int, trackColor: Color, onChange: (Int) -> Unit) {
    // alpha28 起 Slider(value=…) 无状态重载已弃用 → 走 SliderState。
    // 拖动期间以滑条为准;松手后再把外部值(点色板预设)同步回来。
    val sliderState = rememberSliderState(value = value.toFloat(), trackRange = 0f..255f)
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(value, dragging) { if (!dragging) sliderState.value = value.toFloat() }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(trackColor)
                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
            )
            Spacer(Modifier.width(8.dp))
            Text(label, style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.weight(1f))
            Text("$value", style = MaterialTheme.typography.bodySmall)
        }
        Slider(
            state = sliderState,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = label },
            onValueChange = {
                dragging = true
                sliderState.value = it
                onChange(it.toInt())
            },
            onValueChangeFinished = { dragging = false },
            // 同一通道的颜色也用于轨道和滑块，让控件含义一眼可见。
            colors = SliderDefaults.colors(
                thumbColor = trackColor,
                activeTrackColor = trackColor,
            ),
        )
    }
}

// ───────────────────────── 空状态 ─────────────────────────

@Composable
private fun NotConnectedContent(strings: io.github.wxmyyds.coldfront.ui.i18n.AppStrings, onConnect: () -> Unit) {
    // 与 Home 共用圆形图标空状态，不使用卡片包裹内容。
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = optionContainerColor(MaterialTheme.colorScheme),
        ) {
            Box(
                modifier = Modifier.size(112.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.materialsymbols_ic_palette_rounded_filled),
                    contentDescription = null,
                    modifier = Modifier.size(56.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(strings.rgbConnectFirst, style = EmphasizedTypography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Button(onClick = onConnect, shapes = ButtonDefaults.shapes()) {
            Text(strings.rgbGoConnect)
        }
    }
}

@Composable
private fun SyncingNotice(strings: io.github.wxmyyds.coldfront.ui.i18n.AppStrings) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = optionContainerColor(MaterialTheme.colorScheme)),
    ) {
        Text(
            strings.rgbSyncing,
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun NotSupportedCard(strings: io.github.wxmyyds.coldfront.ui.i18n.AppStrings) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = optionContainerColor(MaterialTheme.colorScheme),
        ),
    ) {
        Column(
            Modifier.padding(32.dp).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                painterResource(R.drawable.materialsymbols_ic_ac_unit_rounded_filled),
                contentDescription = null,
                modifier = Modifier.size(64.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(strings.rgbNotSupported, style = MaterialTheme.typography.titleMedium)
        }
    }
}
