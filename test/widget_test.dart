import 'package:flutter_test/flutter_test.dart';
import 'package:phone_to_webcam/main.dart';

void main() {
  testWidgets("l'écran principal affiche les réglages et le bouton Démarrer", (tester) async {
    await tester.pumpWidget(const PhoneToWebcamApp());
    await tester.pump();
    expect(find.text('Phone to Webcam'), findsOneWidget);
    expect(find.text('Arrière'), findsOneWidget);
    expect(find.text('720p'), findsOneWidget);
    expect(find.text('Démarrer'), findsOneWidget);
    expect(find.text('Diffusion arrêtée'), findsOneWidget);
  });
}
