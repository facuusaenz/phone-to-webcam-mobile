import 'package:material_ui/material_ui.dart';

import 'src/diffusion.dart';
import 'src/ui/ecran_diffusion.dart';
import 'src/ui/theme.dart';

void main() => runApp(const PhoneToWebcamApp());

class PhoneToWebcamApp extends StatelessWidget {
  const PhoneToWebcamApp({super.key, this.diffusion});

  /// Injectable pour les tests.
  final Diffusion? diffusion;

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Phone to Webcam',
      debugShowCheckedModeBanner: false,
      theme: themeApplication(Brightness.light),
      darkTheme: themeApplication(Brightness.dark),
      home: EcranDiffusion(diffusion: diffusion),
    );
  }
}
