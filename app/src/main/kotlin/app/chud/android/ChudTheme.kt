package app.chud.android

import android.content.Context
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit

internal class AppearancePreferences(context: Context, file: String = "chud_appearance") {
    private val stored = context.getSharedPreferences(file, Context.MODE_PRIVATE)
    val tables = TableLayoutPreferences(context, "$file.tables")
    init {
        // The owner retired palette switching. Discard its obsolete preference.
        if(stored.contains("theme"))stored.edit {remove("theme")}
    }
    var systemTypeface by mutableStateOf(stored.getBoolean("system_typeface", false))
        private set
    var hasSeenParodyNotice by mutableStateOf(stored.getBoolean("parody_notice_seen", false))
        private set
    fun acknowledgeParodyNotice() {
        stored.edit { putBoolean("parody_notice_seen", true) }
        hasSeenParodyNotice = true
    }
    fun selectSystemTypeface(value: Boolean) {
        systemTypeface = value
        stored.edit { putBoolean("system_typeface", value) }
    }
}

internal val ChudBodyFont = FontFamily(Font(R.font.chud_barlow_regular), Font(R.font.chud_barlow_medium, FontWeight.Medium),
    Font(R.font.chud_barlow_semibold, FontWeight.SemiBold), Font(R.font.chud_barlow_bold, FontWeight.Bold))
internal val ChudHeadingFont = FontFamily(Font(R.font.chud_russo))
internal val ChudBrandFont = FontFamily(Font(R.font.chud_brand))
internal val ChudStencilFont = FontFamily(Font(R.font.chud_stencil))

private fun mekTypography(system: Boolean): Typography {
    val body = if(system) FontFamily.Default else ChudBodyFont
    val heading = if(system) FontFamily.Default else ChudHeadingFont
    fun body(size: Int, height: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(fontFamily=body,fontSize=size.sp,lineHeight=height.sp,fontWeight=weight)
    fun title(size: Int, height: Int) = TextStyle(fontFamily=heading,fontSize=size.sp,lineHeight=height.sp,fontWeight=FontWeight.Normal,fontSynthesis=FontSynthesis.None)
    return Typography(displayLarge=title(40,46),displayMedium=title(34,40),displaySmall=title(28,34),
        headlineLarge=title(28,35),headlineMedium=title(25,32),headlineSmall=title(22,29),
        titleLarge=title(21,28),titleMedium=body(18,24,FontWeight.SemiBold),titleSmall=body(16,22,FontWeight.SemiBold),
        bodyLarge=body(17,25),bodyMedium=body(16,23),bodySmall=body(14,20),
        labelLarge=body(16,21,FontWeight.SemiBold),labelMedium=body(14,19,FontWeight.SemiBold),labelSmall=body(12,17,FontWeight.Medium))
}

internal val chudMekColors = darkColorScheme(
    primary = Color(0xFFB7E35D),
    onPrimary = Color(0xFF162009),
    primaryContainer = Color(0xFFB7E35D),
    onPrimaryContainer = Color(0xFF162009),
    secondary = Color(0xFFCDD6B8),
    onSecondary = Color(0xFF1C2815),
    tertiary = Color(0xFFD2B34C),
    onTertiary = Color(0xFF302600),
    tertiaryContainer = Color(0xFF4F4423),
    onTertiaryContainer = Color(0xFFEAE5D3),
    secondaryContainer = Color(0xFF34432B),
    onSecondaryContainer = Color(0xFFEAE5D3),
    background = Color(0xFF111510),
    onBackground = Color(0xFFEAE5D3),
    surface = Color(0xFF111510),
    onSurface = Color(0xFFEAE5D3),
    surfaceContainer = Color(0xFF1D241B),
    surfaceContainerLowest = Color(0xFF0C100B),
    surfaceContainerLow = Color(0xFF171D14),
    surfaceContainerHigh = Color(0xFF283125),
    surfaceContainerHighest = Color(0xFF35412E),
    onSurfaceVariant = Color(0xFFB5BEAC),
    outline = Color(0xFF92977E),
    outlineVariant = Color(0xFF4B5741),
    inverseSurface = Color(0xFFEAE5D3),
    inverseOnSurface = Color(0xFF242C20),
    inversePrimary = Color(0xFF3D650C),
    surfaceTint = Color(0xFFB7E35D),
    error = Color(0xFFFFB5AB),
)

@Composable
internal fun ChudTheme(systemTypeface: Boolean = false, content: @Composable () -> Unit) {
    val image=ImageBitmap.imageResource(R.drawable.chud_steel_grain)
    val grain=remember(image){ShaderBrush(ImageShader(image,TileMode.Repeated,TileMode.Repeated))}
    CompositionLocalProvider(LocalMekGrain provides grain) {
    MaterialTheme(colorScheme = chudMekColors,
        typography=mekTypography(systemTypeface),
        shapes=Shapes(extraSmall=CutCornerShape(4.dp),small=CutCornerShape(6.dp),medium=CutCornerShape(9.dp),large=CutCornerShape(12.dp),extraLarge=CutCornerShape(16.dp)),content = content)
    }
}
