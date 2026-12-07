package io.github.wxmyyds.coldfront.ui.theme

import io.github.wxmyyds.coldfront.data.PaletteStyles

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.colorResource

/**
 * MD3E 主题使用 [MaterialExpressiveTheme] 和 [MotionScheme.expressive] 弹簧动效。
 *
 * 开启动态取色时，种子取自系统动态色板的 accent 资源；关闭时使用品牌紫灰。
 * 两种种子都交给 [colorSchemeFromSeed]，再按设置中的调色板生成颜色变体。所有 surface
 * 角色色都由种子生成，没有硬编码颜色值。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RedmagicCoolerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    palette: String = PaletteStyles.DEFAULT,
    content: @Composable () -> Unit,
) {
    // 先检查系统版本再读取资源，因为 Android 12 以下没有此资源。
    // 使用 Compose 的 colorResource 而不是 Context.getColor，让资源随系统配置变化重新读取，
    // 例如壁纸或深浅模式变化时。
    val dynamicSeed = if (dynamicColor && ThemeSeed.supportsDynamic()) {
        colorResource(ThemeSeed.dynamicResourceId())
    } else {
        null
    }
    val colorScheme = remember(dynamicSeed, darkTheme, palette) {
        // 页面底色使用 surfaceContainer；SPEC_2025 会把 background 重映射到 surface。
        pageLayerScheme(colorSchemeFromSeed(dynamicSeed ?: BrandSeed, darkTheme, palette))
    }
    val motionScheme = remember { MotionScheme.expressive() }
    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = motionScheme,
        typography = AppTypography,
        shapes = AppShapes,
        content = content,
    )
}
