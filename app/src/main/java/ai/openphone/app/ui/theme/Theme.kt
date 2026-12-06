package ai.openphone.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Theme ported from mobile-agent (com.tecnicalbot.mobileagent, MIT) —
 * src/constants/theme-tokens.js + src/app/global.css + tailwind.config.js.
 *
 * Light: bg #F7F7F9, card #F0F0F3, selected/accent #E0E1E6, text #000,
 *        textSecondary #60646C, border #D4D7DE, input #FFF, destructive #DC2626
 * Dark:  bg #141618, card #212225, popover/input #181A1D, secondary/muted/accent #2E3135,
 *        text #FFF, textSecondary #B0B4BA, border #3A3F46, destructive #EF4444
 * Radius: ui 16, card 24, pill 32. Spacing 2/4/8/16/24/32/64. Max content width 800.
 *
 * OpenPhone keeps one brand accent (orange) for the model chip in the chat top bar;
 * everything else follows the ported palette (their "primary" is foreground/white).
 */

// ---- semantic tokens (dark is the app's theme) ----
val Bg = Color(0xFF141618)
val Card = Color(0xFF212225)
val Popover = Color(0xFF181A1D)
val Secondary = Color(0xFF2E3135)
val Border = Color(0xFF3A3F46)
val TextSecondary = Color(0xFFB0B4BA)
val Destructive = Color(0xFFEF4444)
val LightBg = Color(0xFFF7F7F9)

/** OpenPhone brand accent (kept from the black/gray/orange request) — used for the
 *  model chip and primary actions. */
val Accent = Color(0xFFFF6A00)

// ---- dark syntax-highlight palette (theme-tokens.js) ----
val SyntaxComment = Color(0xFFAEB4BF)
val SyntaxConstant = Color(0xFFFF7B86)
val SyntaxFunction = Color(0xFF79C0FF)
val SyntaxKeyword = Color(0xFFD2A8FF)
val SyntaxNumber = Color(0xFFF2A65A)
val SyntaxOperator = Color(0xFF61D4DF)
val SyntaxRegex = Color(0xFFE5C07B)
val SyntaxString = Color(0xFF76D39B)

// ---- radii (tailwind: rounded-ui 16, rounded-card 24, rounded-pill 32) ----
val RadiusUi = 16.dp
val RadiusCard = 24.dp
val RadiusPill = 32.dp

/** Max chat content width (MaxContentWidth = 800). */
const val MaxContentWidthDp = 800

private val OpenPhoneDark = darkColorScheme(
    primary = Color(0xFFFFFFFF),
    onPrimary = Color(0xFF000000),
    secondary = Secondary,
    onSecondary = Color(0xFFFFFFFF),
    background = Bg,
    onBackground = Color(0xFFFFFFFF),
    surface = Card,
    onSurface = Color(0xFFFFFFFF),
    surfaceVariant = Secondary,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLow = Popover,
    surfaceContainer = Card,
    surfaceContainerHigh = Secondary,
    error = Destructive,
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFF3B1215),
    onErrorContainer = Color(0xFFFFB4AB),
    outline = Border,
    outlineVariant = Secondary,
    surfaceTint = Color(0xFFFFFFFF),
)

private val OpenPhoneLight = lightColorScheme(
    primary = Color(0xFF000000),
    onPrimary = Color(0xFFFFFFFF),
    secondary = Color(0xFFE0E1E6),
    onSecondary = Color(0xFF000000),
    background = LightBg,
    onBackground = Color(0xFF000000),
    surface = Color(0xFFF0F0F3),
    onSurface = Color(0xFF000000),
    surfaceVariant = Color(0xFFE0E1E6),
    onSurfaceVariant = Color(0xFF60646C),
    error = Color(0xFFDC2626),
    onError = Color(0xFFFFFFFF),
    outline = Color(0xFFD4D7DE),
    outlineVariant = Color(0xFFE0E1E6),
)

@Composable
fun OpenPhoneTheme(darkTheme: Boolean = true, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) OpenPhoneDark else OpenPhoneLight,
        shapes = MaterialTheme.shapes.copy(
            extraSmall = RoundedCornerShape(8.dp),
            small = RoundedCornerShape(RadiusUi),
            medium = RoundedCornerShape(RadiusUi),
            large = RoundedCornerShape(RadiusCard),
            extraLarge = RoundedCornerShape(RadiusPill),
        ),
        content = content,
    )
}
