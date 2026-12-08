package com.xymusic.app.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val SystemSans = FontFamily.SansSerif

// Refined modern editorial type hierarchy using the Android system sans family.
val Typography =
    Typography(
        displayLarge =
        TextStyle(
            fontFamily = SystemSans,
            fontWeight = FontWeight.Bold,
            fontSize = 40.sp,
            lineHeight = 46.sp,
            letterSpacing = (-0.6).sp,
        ),
        displayMedium =
        TextStyle(
            fontFamily = SystemSans,
            fontWeight = FontWeight.Bold,
            fontSize = 34.sp,
            lineHeight = 40.sp,
            letterSpacing = (-0.5).sp,
        ),
        displaySmall =
        TextStyle(
            fontFamily = SystemSans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 28.sp,
            lineHeight = 34.sp,
            letterSpacing = (-0.3).sp,
        ),
        headlineLarge =
        TextStyle(
            fontFamily = SystemSans,
            fontWeight = FontWeight.Bold,
            fontSize = 30.sp,
            lineHeight = 36.sp,
            letterSpacing = (-0.45).sp,
        ),
        headlineMedium =
        TextStyle(
            fontFamily = SystemSans,
            fontWeight = FontWeight.Bold,
            fontSize = 22.sp,
            lineHeight = 28.sp,
            letterSpacing = (-0.25).sp,
        ),
        headlineSmall =
        TextStyle(
            fontFamily = SystemSans,
            fontWeight = FontWeight.Bold,
            fontSize = 19.sp,
            lineHeight = 24.sp,
            letterSpacing = (-0.2).sp,
        ),
        titleLarge =
        TextStyle(
            fontFamily = SystemSans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 19.sp,
            lineHeight = 24.sp,
            letterSpacing = (-0.15).sp,
        ),
        titleMedium =
        TextStyle(
            fontFamily = SystemSans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 16.sp,
            lineHeight = 22.sp,
            letterSpacing = (-0.1).sp,
        ),
        titleSmall =
        TextStyle(
            fontFamily = SystemSans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.5.sp,
            lineHeight = 19.sp,
            letterSpacing = 0.sp,
        ),
        bodyLarge =
        TextStyle(
            fontFamily = SystemSans,
            fontWeight = FontWeight.Normal,
            fontSize = 15.5.sp,
            lineHeight = 21.sp,
            letterSpacing = 0.sp,
        ),
        bodyMedium =
        TextStyle(
            fontFamily = SystemSans,
            fontWeight = FontWeight.Normal,
            fontSize = 13.5.sp,
            lineHeight = 18.sp,
            letterSpacing = 0.sp,
        ),
        bodySmall =
        TextStyle(
            fontFamily = SystemSans,
            fontWeight = FontWeight.Normal,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            letterSpacing = 0.05.sp,
        ),
        labelLarge =
        TextStyle(
            fontFamily = SystemSans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
            lineHeight = 18.sp,
            letterSpacing = 0.sp,
        ),
        labelMedium =
        TextStyle(
            fontFamily = SystemSans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 12.5.sp,
            lineHeight = 16.sp,
            letterSpacing = 0.05.sp,
        ),
        labelSmall =
        TextStyle(
            fontFamily = SystemSans,
            fontWeight = FontWeight.Medium,
            fontSize = 10.5.sp,
            lineHeight = 13.sp,
            letterSpacing = 0.15.sp,
        ),
    )
