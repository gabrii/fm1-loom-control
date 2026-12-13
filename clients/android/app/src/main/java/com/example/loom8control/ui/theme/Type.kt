package com.example.loom8control.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.example.loom8control.R

/**
 * Barlow Semi Condensed — the exact font family rendered by LOOM-8 firmware (`tools/gen_font.py`,
 * `base/assets/fonts/BarlowSemiCondensed-*.ttf`, SIL Open Font License 1.1).
 *
 * Uses OpenType tabular figures (`tnum`) matching LOOM-8's firmware renderer so BPM, millisecond
 * timings, percentages, and track/pattern/scene numbers never jitter horizontally.
 */
val LoomFontFamily = FontFamily(
    Font(R.font.barlow_semi_condensed_medium, FontWeight.Normal),
    Font(R.font.barlow_semi_condensed_medium, FontWeight.Medium),
    Font(R.font.barlow_semi_condensed_semibold, FontWeight.SemiBold),
    Font(R.font.barlow_semi_condensed_bold, FontWeight.Bold),
)

private val BaseLoomTextStyle = TextStyle(
    fontFamily = LoomFontFamily,
    fontFeatureSettings = "tnum",
)

val Typography = Typography(
    displayLarge = BaseLoomTextStyle.copy(fontWeight = FontWeight.Bold, fontSize = 32.sp),
    headlineMedium = BaseLoomTextStyle.copy(fontWeight = FontWeight.SemiBold, fontSize = 24.sp),
    titleLarge = BaseLoomTextStyle.copy(fontWeight = FontWeight.Bold, fontSize = 20.sp),
    titleMedium = BaseLoomTextStyle.copy(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
    bodyLarge = BaseLoomTextStyle.copy(fontWeight = FontWeight.Medium, fontSize = 15.sp),
    bodyMedium = BaseLoomTextStyle.copy(fontWeight = FontWeight.Medium, fontSize = 13.sp),
    labelLarge = BaseLoomTextStyle.copy(fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
    labelMedium = BaseLoomTextStyle.copy(fontWeight = FontWeight.SemiBold, fontSize = 11.sp),
    labelSmall = BaseLoomTextStyle.copy(fontWeight = FontWeight.SemiBold, fontSize = 10.sp),
)
