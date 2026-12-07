package com.example.ui.theme

import androidx.compose.ui.graphics.Color

// Grandmaster Atelier Dark Palette
val ObsidianBg = Color(0xFF0B1117)
val ObsidianSurface = Color(0xFF131C26)
val ObsidianSurfaceVariant = Color(0xFF1C2733)
val ObsidianOutline = Color(0xFF2D3C4E)

val EmeraldPrimary = Color(0xFF10B981)
val EmeraldOnPrimary = Color(0xFF042218)
val EmeraldContainer = Color(0xFF0B3B2D)
val EmeraldOnContainer = Color(0xFFA7F3D0)

val AmberSecondary = Color(0xFFF59E0B)
val AmberOnSecondary = Color(0xFF2A1800)
val AmberContainer = Color(0xFF422802)
val AmberOnContainer = Color(0xFFFDE68A)

val SkyTertiary = Color(0xFF38BDF8)
val SkyOnTertiary = Color(0xFF002436)
val SkyContainer = Color(0xFF0C354A)
val SkyOnContainer = Color(0xFFBAE6FD)

val CoralError = Color(0xFFEF4444)
val CoralOnError = Color(0xFF2A0505)
val CoralContainer = Color(0xFF4B1113)
val CoralOnContainer = Color(0xFFFECACA)

// Warm Alabaster Light Palette
val AlabasterBg = Color(0xFFF7F6F2)
val AlabasterSurface = Color(0xFFFFFFFF)
val AlabasterSurfaceVariant = Color(0xFFECEAE3)
val AlabasterOutline = Color(0xFFCFCBC0)

val EmeraldLightPrimary = Color(0xFF059669)
val EmeraldLightContainer = Color(0xFFD1FAE5)
val EmeraldLightOnContainer = Color(0xFF064E3B)

val AmberLightSecondary = Color(0xFFD97706)
val AmberLightContainer = Color(0xFFFEF3C7)
val AmberLightOnContainer = Color(0xFF78350F)

val SkyLightTertiary = Color(0xFF0284C7)
val SkyLightContainer = Color(0xFFE0F2FE)
val SkyLightOnContainer = Color(0xFF0C4A6E)

// Move Classification Semantic Colors
val EvalBrilliant = Color(0xFF06B6D4)
val EvalGreat = Color(0xFF38BDF8)
val EvalBest = Color(0xFF10B981)
val EvalGood = Color(0xFF84CC16)
val EvalBook = Color(0xFFA855F7)
val EvalForced = Color(0xFF94A3B8)
val EvalInaccuracy = Color(0xFFF59E0B)
val EvalMistake = Color(0xFFF97316)
val EvalMiss = Color(0xFFF43F5E)
val EvalBlunder = Color(0xFFEF4444)

data class BoardThemeColors(
    val id: String,
    val displayName: String,
    val lightSquare: Color,
    val darkSquare: Color,
    val selectedSquare: Color,
    val lastMoveLight: Color,
    val lastMoveDark: Color,
    val premoveSquare: Color,
    val checkHighlight: Color,
)

val ChessBoardThemes: List<BoardThemeColors> = listOf(
    BoardThemeColors(
        id = "emerald_slate",
        displayName = "Emerald Slate",
        lightSquare = Color(0xFFE2E8F0),
        darkSquare = Color(0xFF47695E),
        selectedSquare = Color(0xAA10B981),
        lastMoveLight = Color(0x99F59E0B),
        lastMoveDark = Color(0x99D97706),
        premoveSquare = Color(0x9938BDF8),
        checkHighlight = Color(0xCCEF4444),
    ),
    BoardThemeColors(
        id = "classic_wood",
        displayName = "Classic Walnut",
        lightSquare = Color(0xFFF0D9B5),
        darkSquare = Color(0xFFB58863),
        selectedSquare = Color(0x996495ED),
        lastMoveLight = Color(0x99CDD26A),
        lastMoveDark = Color(0x99AAA23A),
        premoveSquare = Color(0x9938BDF8),
        checkHighlight = Color(0xCCDC2626),
    ),
    BoardThemeColors(
        id = "tournament_green",
        displayName = "Tournament Green",
        lightSquare = Color(0xFFEEEED2),
        darkSquare = Color(0xFF769656),
        selectedSquare = Color(0x99F6F669),
        lastMoveLight = Color(0x99BACA44),
        lastMoveDark = Color(0x9995A830),
        premoveSquare = Color(0x990EA5E9),
        checkHighlight = Color(0xCCEF4444),
    ),
    BoardThemeColors(
        id = "midnight_blue",
        displayName = "Midnight Blue",
        lightSquare = Color(0xFFDDE6ED),
        darkSquare = Color(0xFF4A6FA5),
        selectedSquare = Color(0x9910B981),
        lastMoveLight = Color(0x9960A5FA),
        lastMoveDark = Color(0x993B82F6),
        premoveSquare = Color(0x99F59E0B),
        checkHighlight = Color(0xCCEF4444),
    ),
    BoardThemeColors(
        id = "obsidian_gold",
        displayName = "Obsidian Gold",
        lightSquare = Color(0xFFE7DFCF),
        darkSquare = Color(0xFF333942),
        selectedSquare = Color(0xAAF59E0B),
        lastMoveLight = Color(0x99FBBF24),
        lastMoveDark = Color(0x99B45309),
        premoveSquare = Color(0x9938BDF8),
        checkHighlight = Color(0xCCEF4444),
    ),
    BoardThemeColors(
        id = "rose_marble",
        displayName = "Rose Marble",
        lightSquare = Color(0xFFF9ECEF),
        darkSquare = Color(0xFF8C4A5E),
        selectedSquare = Color(0x99F43F5E),
        lastMoveLight = Color(0x99FDA4AF),
        lastMoveDark = Color(0x99BE123C),
        premoveSquare = Color(0x9938BDF8),
        checkHighlight = Color(0xCCDC2626),
    ),
    BoardThemeColors(
        id = "nordic_frost",
        displayName = "Nordic Frost",
        lightSquare = Color(0xFFF0F7FA),
        darkSquare = Color(0xFF5B7D8C),
        selectedSquare = Color(0x990EA5E9),
        lastMoveLight = Color(0x997DD3FC),
        lastMoveDark = Color(0x990284C7),
        premoveSquare = Color(0x9910B981),
        checkHighlight = Color(0xCCEF4444),
    ),
    BoardThemeColors(
        id = "amber_atelier",
        displayName = "Amber Atelier",
        lightSquare = Color(0xFFF6E7CB),
        darkSquare = Color(0xFF9C5B34),
        selectedSquare = Color(0x99F59E0B),
        lastMoveLight = Color(0x99FCD34D),
        lastMoveDark = Color(0x99D97706),
        premoveSquare = Color(0x9938BDF8),
        checkHighlight = Color(0xCCEF4444),
    ),
    BoardThemeColors(
        id = "high_contrast",
        displayName = "High Contrast",
        lightSquare = Color(0xFFFFFFFF),
        darkSquare = Color(0xFF1F2937),
        selectedSquare = Color(0xCC06B6D4),
        lastMoveLight = Color(0xCCFACC15),
        lastMoveDark = Color(0xCCCA8A04),
        premoveSquare = Color(0xCC38BDF8),
        checkHighlight = Color(0xFFFF0000),
    ),
    BoardThemeColors(
        id = "colorblind",
        displayName = "Colorblind Safe",
        lightSquare = Color(0xFFF4F1E8),
        darkSquare = Color(0xFF3E6C9B),
        selectedSquare = Color(0xCCF59E0B),
        lastMoveLight = Color(0xAAFB923C),
        lastMoveDark = Color(0xAAEA580C),
        premoveSquare = Color(0xAA22D3EE),
        checkHighlight = Color(0xFFD946EF),
    ),
)

data class PieceStyleOption(
    val id: String,
    val displayName: String,
    val description: String,
)

val ChessPieceStyles: List<PieceStyleOption> = listOf(
    PieceStyleOption("classic", "Classic Staunton", "Traditional ivory and dark slate pieces"),
    PieceStyleOption("modern", "Modern", "Sleek cool-silver and carbon silhouettes"),
    PieceStyleOption("minimal", "Minimal", "Clean flat high-legibility geometry"),
    PieceStyleOption("wooden", "Wooden", "Warm maple & rosewood tones"),
    PieceStyleOption("high_contrast", "High Contrast", "Maximum black/white border contrast"),
    PieceStyleOption("3d", "3D Bevel", "Layered drop-shadow & rim depth"),
    PieceStyleOption("gothic", "Gothic Steel", "Crisp forged steel and crimson-accented outlines"),
    PieceStyleOption("neon_cyber", "Neon Cyber", "Luminous cyan white vs electric magenta black"),
    PieceStyleOption("royal_marble", "Royal Marble", "Warm alabaster ivory vs imperial gold-trimmed obsidian"),
)

