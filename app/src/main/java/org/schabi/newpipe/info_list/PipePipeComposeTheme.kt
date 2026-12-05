package org.schabi.newpipe.info_list

import android.content.Context
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.preference.PreferenceManager
import org.schabi.newpipe.R
import org.schabi.newpipe.util.ThemeHelper

@Composable
fun PipePipeComposeTheme(
    context: Context,
    content: @Composable () -> Unit
) {
    val colorScheme = remember(context) {
        resolveComposeColorScheme(context)
    }

    MaterialTheme(colorScheme = colorScheme, content = content)
}

private fun resolveComposeColorScheme(context: Context): ColorScheme {
    val background = Color(ThemeHelper.resolveColorFromAttr(context, R.attr.windowBackground))
    val onSurface = Color(ThemeHelper.resolveColorFromAttr(context, android.R.attr.textColorPrimary))
    val onSurfaceVariant = Color(ThemeHelper.resolveColorFromAttr(context, android.R.attr.textColorSecondary))
    val surfaceVariant = Color(ThemeHelper.resolveColorFromAttr(context, R.attr.card_item_background_color))
    val outline = Color(ThemeHelper.resolveColorFromAttr(context, R.attr.border_color))
    val contrastBackground = Color(ThemeHelper.resolveColorFromAttr(context, R.attr.contrast_background_color))
    val resources = context.resources
    val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    val selectedTheme = preferences.getString(
        context.getString(R.string.theme_key),
        resources.getString(R.string.default_theme_value)
    )
    val isLight = when (selectedTheme) {
        resources.getString(R.string.light_theme_key) -> true
        resources.getString(R.string.auto_device_theme_key) -> !ThemeHelper.isDeviceDarkThemeEnabled(context)
        else -> false
    }

    return if (isLight) {
        lightColorScheme(
            primary = onSurface,
            onPrimary = background,
            primaryContainer = surfaceVariant,
            onPrimaryContainer = onSurface,
            secondary = onSurface,
            onSecondary = background,
            secondaryContainer = surfaceVariant,
            onSecondaryContainer = onSurface,
            background = background,
            onBackground = onSurface,
            surface = background,
            onSurface = onSurface,
            surfaceVariant = surfaceVariant,
            onSurfaceVariant = onSurfaceVariant,
            outline = outline,
            outlineVariant = contrastBackground,
            scrim = Color.Black
        )
    } else {
        darkColorScheme(
            primary = onSurface,
            onPrimary = background,
            primaryContainer = surfaceVariant,
            onPrimaryContainer = onSurface,
            secondary = onSurface,
            onSecondary = background,
            secondaryContainer = surfaceVariant,
            onSecondaryContainer = onSurface,
            background = background,
            onBackground = onSurface,
            surface = background,
            onSurface = onSurface,
            surfaceVariant = surfaceVariant,
            onSurfaceVariant = onSurfaceVariant,
            outline = outline,
            outlineVariant = contrastBackground,
            scrim = Color.Black
        )
    }
}
