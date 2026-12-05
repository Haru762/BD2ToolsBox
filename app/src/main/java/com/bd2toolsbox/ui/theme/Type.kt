package com.bd2toolsbox.ui.theme

import androidx.compose.material3.Typography as MaterialTypography
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val materialTypography = MaterialTypography()

/** 保留 Material3 的字型回退、字号和行高，以粗细和字距区分各层级文字。 */
val Typography = materialTypography.copy(
    headlineMedium = materialTypography.headlineMedium.copy(
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.3).sp
    ),
    headlineSmall = materialTypography.headlineSmall.copy(
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.2).sp
    ),
    titleLarge = materialTypography.titleLarge.copy(fontWeight = FontWeight.Bold),
    titleMedium = materialTypography.titleMedium.copy(
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.05.sp
    ),
    titleSmall = materialTypography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    bodyLarge = materialTypography.bodyLarge.copy(letterSpacing = 0.1.sp),
    bodySmall = materialTypography.bodySmall.copy(letterSpacing = 0.15.sp),
    labelLarge = materialTypography.labelLarge.copy(
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.15.sp
    )
)
