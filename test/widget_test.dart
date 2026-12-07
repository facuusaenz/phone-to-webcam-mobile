import 'package:flutter_test/flutter_test.dart';
import 'package:phonecam/main.dart';

void main() {
  testWidgets("l'écran principal affiche les réglages et le bouton Démarrer", (tester) async {
    await tester.pumpWidget(const PhoneCamApp());
    await tester.pump();
    expect(find.text('PhoneCam'), findsOneWidget);
    expect(find.text('Arrière'), findsOneWidget);
    expect(find.text('720p'), findsOneWidget);
    expect(find.text('Démarrer'), findsOneWidget);
    expect(find.text('Diffusion arrêtée'), findsOneWidget);
  });
}
