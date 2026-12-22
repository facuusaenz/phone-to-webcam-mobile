import 'package:material_ui/material_ui.dart';

/// Mêmes couleurs que l'application PC.
const couleurAccentSombre = Color(0xFF6FD0C8);

/// Fond de l'écran de diffusion, comme la zone vidéo du PC.
const couleurScene = Color(0xFF0C0F10);
const couleurSceneBarre = Color(0xFF1D2425);
const couleurSceneTexte = Color(0xFFE3E8E7);
const couleurSceneTexteDoux = Color(0xFFA3AEAD);

ThemeData themeApplication(Brightness luminosite) {
  final sombre = luminosite == Brightness.dark;
  final couleurs = ColorScheme.fromSeed(seedColor: const Color(0xFF0B6B6B), brightness: luminosite).copyWith(
    primary: sombre ? couleurAccentSombre : const Color(0xFF0B6B6B),
    onPrimary: sombre ? const Color(0xFF00302D) : Colors.white,
    surface: sombre ? const Color(0xFF15191A) : const Color(0xFFF7F9F8),
    onSurface: sombre ? const Color(0xFFE3E8E7) : const Color(0xFF172021),
    onSurfaceVariant: sombre ? const Color(0xFFA3AEAD) : const Color(0xFF516060),
    outlineVariant: sombre ? const Color(0xFF2E3738) : const Color(0xFFD5DDDB),
  );
  const rayon = BorderRadius.all(Radius.circular(8));
  return ThemeData(
    colorScheme: couleurs,
    useMaterial3: true,
    scaffoldBackgroundColor: couleurs.surface,
    dividerTheme: DividerThemeData(color: couleurs.outlineVariant, space: 1, thickness: 1),
    inputDecorationTheme: const InputDecorationTheme(
      isDense: true,
      border: OutlineInputBorder(borderRadius: rayon),
    ),
    filledButtonTheme: FilledButtonThemeData(
      style: FilledButton.styleFrom(
        minimumSize: const Size(0, 44),
        shape: const RoundedRectangleBorder(borderRadius: rayon),
      ),
    ),
    outlinedButtonTheme: OutlinedButtonThemeData(
      style: OutlinedButton.styleFrom(
        minimumSize: const Size(0, 40),
        shape: const RoundedRectangleBorder(borderRadius: rayon),
      ),
    ),
    segmentedButtonTheme: SegmentedButtonThemeData(
      style: SegmentedButton.styleFrom(shape: const RoundedRectangleBorder(borderRadius: rayon)),
    ),
  );
}
