import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:phone_to_webcam/main.dart';
import 'package:phone_to_webcam/src/diffusion.dart';

class FausseDiffusion implements Diffusion {
  FausseDiffusion({this.derniers});

  final ReglagesDiffusion? derniers;
  final evenements = StreamController<EtatDiffusion>.broadcast();
  ReglagesDiffusion? demarree;
  String? camera;
  bool? sombre;

  @override
  Stream<EtatDiffusion> get etats => evenements.stream;

  @override
  Future<void> demarrer(ReglagesDiffusion r) async {
    demarree = r;
    evenements.add(const EtatDiffusion('attente'));
  }

  @override
  Future<void> arreter() async => evenements.add(const EtatDiffusion('arrete'));

  @override
  Future<void> changerCamera(String c) async => camera = c;

  @override
  Future<List<String>> adresses() async => const ['192.168.1.42'];

  @override
  Future<ReglagesDiffusion?> derniersReglages() async => derniers;

  @override
  Future<void> assombrir(bool actif) async => sombre = actif;
}

void main() {
  testWidgets("l'écran principal affiche les réglages et le bouton Démarrer", (tester) async {
    await tester.pumpWidget(const PhoneToWebcamApp());
    await tester.pump();
    expect(find.text('Phone to Webcam'), findsOneWidget);
    expect(find.text('Arrière'), findsOneWidget);
    expect(find.text('720p'), findsOneWidget);
    expect(find.text('Diffusion arrêtée'), findsOneWidget);
    // Toujours visible, sans faire défiler.
    expect(find.text('Démarrer').hitTestable(), findsOneWidget);
  });

  testWidgets('reprend les derniers réglages et suit la diffusion', (tester) async {
    tester.view.physicalSize = const Size(360, 640);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    const derniers = ReglagesDiffusion(camera: 'avant', largeur: 1920, hauteur: 1080, ips: 15, debit: 2000000);
    final d = FausseDiffusion(derniers: derniers);
    await tester.pumpWidget(PhoneToWebcamApp(diffusion: d));
    await tester.pump();

    await tester.tap(find.byKey(const Key('bouton-diffusion')));
    await tester.pump();
    await tester.pump();
    expect(d.demarree?.versMap(), derniers.versMap());
    expect(find.text('En attente du PC'), findsOneWidget);
    expect(find.text('192.168.1.42'), findsOneWidget);
    expect(find.text('Résolution'), findsNothing);

    d.evenements.add(const EtatDiffusion('connecte', {'pc': 'pc', 'largeur': 1920, 'hauteur': 1080, 'camera': 'avant'}));
    await tester.pump();
    await tester.pump();
    expect(find.text('En direct'), findsOneWidget);
    await tester.tap(find.text('Arrière'));
    expect(d.camera, 'arriere');

    // Écran noir : un appui le rallume, une erreur aussi.
    await tester.tap(find.byKey(const Key('assombrir')));
    await tester.pump();
    expect(d.sombre, isTrue);
    await tester.tap(find.byKey(const Key('ecran-sombre')));
    await tester.pump();
    expect(d.sombre, isFalse);
    await tester.tap(find.byKey(const Key('assombrir')));
    await tester.pump();
    d.evenements.add(const EtatDiffusion('erreur', {'message': 'caméra occupée'}));
    await tester.pump();
    await tester.pump();
    expect(d.sombre, isFalse);
    expect(find.text('caméra occupée'), findsOneWidget);
    expect(find.text('Démarrer'), findsOneWidget);
  });
}
