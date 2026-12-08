package io.github.wxmyyds.coldfront.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.res.colorResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class AppTheme(val colors: ColorScheme, val dark: Boolean)

/** Render the first real screen only after its colors are ready; keep it mounted on theme edits. */
@Composable
internal fun rememberAppTheme(dark: Boolean, dynamicColor: Boolean, palette: String): State<AppTheme?> {
    // 先检查系统版本再读取资源，因为 Android 12 以下没有此资源。
    // 使用 Compose 的 colorResource 而不是 Context.getColor，让资源随系统配置变化重新读取，
    // 例如壁纸或深浅模式变化时。
    val seed = if (dynamicColor && ThemeSeed.supportsDynamic()) {
        colorResource(ThemeSeed.dynamicResourceId())
    } else {
        BrandSeed
    }
    return produceState<AppTheme?>(null, seed, dark, palette) {
        value = withContext(Dispatchers.Default) {
            AppTheme(pageLayerScheme(colorSchemeFromSeed(seed, dark, palette)), dark)
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun RedmagicCoolerTheme(theme: AppTheme, content: @Composable () -> Unit) {
    val motionScheme = remember { MotionScheme.expressive() }
    MaterialExpressiveTheme(
        colorScheme = theme.colors,
        motionScheme = motionScheme,
        typography = AppTypography,
        shapes = AppShapes,
        content = content,
    )
}
