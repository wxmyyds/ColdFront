package io.github.wxmyyds.coldfront.ui

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.wxmyyds.coldfront.R
import io.github.wxmyyds.coldfront.data.AppSettings
import io.github.wxmyyds.coldfront.ui.component.RowIcon
import io.github.wxmyyds.coldfront.ui.component.PageScaffold
import io.github.wxmyyds.coldfront.ui.component.SegmentedDropdownRow
import io.github.wxmyyds.coldfront.ui.component.SegmentedGroup
import io.github.wxmyyds.coldfront.ui.component.SegmentedRow
import io.github.wxmyyds.coldfront.ui.component.SegmentedSwitchRow
import io.github.wxmyyds.coldfront.ui.i18n.LocalStrings
import io.github.wxmyyds.coldfront.data.PaletteStyles

/**
 * 设置页(MD3E 分段选项列表):
 * - 外观组 = 动态取色开关行 + 「主题模式」下拉行；
 * - 通用设置、连接默认设备与关于入口分别成组。
 * 三档主题、三档语言都收成一行 + 下拉菜单：选项本身没有需要常驻展示的信息，
 * 铺成多行只是把页面拉长。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: CoolerViewModel, settings: AppSettings, onAbout: () -> Unit) {
    val strings = LocalStrings.current
    val snapshot by vm.profileSnapshot.collectAsStateWithLifecycle()
    val profiles = snapshot?.profiles.orEmpty()
    val defaultDeviceOptions = listOf<String?>(null) + profiles.map { it.id }
    val defaultDeviceId = snapshot?.defaultProfile?.id
    val dynamicColor = settings.dynamicColor
    val darkMode = settings.darkMode
    val appLanguage = settings.appLanguage
    val palette = settings.palette
    val predictiveBack = settings.predictiveBack
    val supportsDynamicColor = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    // 存储值和展示文案；MainActivity 使用相同的 "system"/"light"/"dark" 值。
    val themeOptions = listOf(
        "system" to strings.settingsFollowSystem,
        "light" to strings.settingsDarkModeLight,
        "dark" to strings.settingsDarkModeDark,
    )
    // 使用语言名称本身，让用户在任何界面语言下都能识别。
    val languageOptions = listOf(
        "system" to strings.settingsFollowSystem,
        "zh" to "中文",
        "en" to "English",
    )
    // 未知存储值按跟随系统显示，避免下拉行为空。
    val themeMode = if (themeOptions.any { it.first == darkMode }) darkMode else "system"
    val language = if (languageOptions.any { it.first == appLanguage }) appLanguage else "system"

    PageScaffold(title = strings.settingsTitle) { inner ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .consumeWindowInsets(inner),
            contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "appearance") {
                SegmentedGroup {
                    item(key = "dynamicColor") {
                        SegmentedSwitchRow(
                            title = strings.settingsDynamicColor,
                            summary = if (supportsDynamicColor) {
                                strings.settingsDynamicColorDesc
                            } else if (strings.langIsZh) {
                                "需要 Android 12 或更高版本"
                            } else {
                                "Requires Android 12 or later"
                            },
                            checked = supportsDynamicColor && dynamicColor,
                            enabled = supportsDynamicColor,
                            onCheckedChange = { if (supportsDynamicColor) vm.setDynamicColor(it) },
                            leadingContent = { RowIcon(R.drawable.materialsymbols_ic_invert_colors_rounded_filled) },
                        )
                    }
                    item(key = "palette") {
                        SegmentedDropdownRow(
                            title = strings.settingsPalette,
                            options = PaletteStyles.all,
                            selected = palette,
                            onSelect = vm::setPalette,
                            optionLabel = { value -> when (value) {
                                PaletteStyles.NEUTRAL -> strings.settingsPaletteNeutral
                                PaletteStyles.VIBRANT -> strings.settingsPaletteVibrant
                                PaletteStyles.EXPRESSIVE -> strings.settingsPaletteExpressive
                                PaletteStyles.RAINBOW -> strings.settingsPaletteRainbow
                                PaletteStyles.FRUIT_SALAD -> strings.settingsPaletteFruitSalad
                                PaletteStyles.MONOCHROME -> strings.settingsPaletteMonochrome
                                PaletteStyles.FIDELITY -> strings.settingsPaletteFidelity
                                PaletteStyles.CONTENT -> strings.settingsPaletteContent
                                else -> strings.settingsPaletteTonalSpot
                            } },
                            leadingContent = { RowIcon(R.drawable.ms_style_fill1_24) },
                        )
                    }
                    item(key = "themeMode") {
                        SegmentedDropdownRow(
                            title = strings.settingsThemeMode,
                            options = themeOptions.map { it.first },
                            selected = themeMode,
                            onSelect = { vm.setDarkMode(it) },
                            optionLabel = { value ->
                                themeOptions.firstOrNull { it.first == value }?.second ?: value
                            },
                            leadingContent = { RowIcon(R.drawable.materialsymbols_ic_dark_mode_rounded_filled) },
                        )
                    }
                }
            }

            item(key = "predictiveBack") {
                SegmentedGroup {
                    item(key = "predictiveBack") {
                        SegmentedSwitchRow(
                            title = strings.settingsPredictiveBack,
                            summary = strings.settingsPredictiveBackDesc,
                            checked = predictiveBack,
                            onCheckedChange = vm::setPredictiveBack,
                            leadingContent = { RowIcon(R.drawable.materialsymbols_ic_swipe_rounded_filled) },
                        )
                    }
                }
            }

            if (snapshot != null) {
                item(key = "defaultDevice") {
                    SegmentedGroup {
                        item(key = "defaultDevice") {
                            SegmentedDropdownRow(
                                title = strings.settingsDefaultDevice,
                                summary = strings.settingsDefaultDeviceDesc,
                                options = defaultDeviceOptions,
                                selected = defaultDeviceId,
                                onSelect = vm::setDefaultDevice,
                                // 档案删除后选中值会变成 null，不会显示已删除设备。
                                optionLabel = { id ->
                                    id?.let { profileId ->
                                        profiles.firstOrNull { it.id == profileId }?.displayName
                                    } ?: strings.settingsDefaultDeviceOff
                                },
                                leadingContent = { RowIcon(R.drawable.materialsymbols_ic_bluetooth_rounded_filled) },
                            )
                        }
                    }
                }
            }

            item(key = "language") {
                SegmentedGroup {
                    item(key = "language") {
                        SegmentedDropdownRow(
                            title = strings.settingsLanguage,
                            options = languageOptions.map { it.first },
                            selected = language,
                            onSelect = { vm.setAppLanguage(it) },
                            optionLabel = { value ->
                                languageOptions.firstOrNull { it.first == value }?.second ?: value
                            },
                            leadingContent = { RowIcon(R.drawable.materialsymbols_ic_language_rounded_filled) },
                        )
                    }
                }
            }

            item(key = "about") {
                SegmentedGroup {
                    item(key = "about") {
                        SegmentedRow(
                            title = strings.settingsAbout,
                            leadingContent = { RowIcon(R.drawable.materialsymbols_ic_info_rounded_filled) },
                            trailingContent = { RowIcon(R.drawable.materialsymbols_ic_chevron_right_rounded_filled) },
                            onClick = onAbout,
                        )
                    }
                }
            }
        }
    }

}
