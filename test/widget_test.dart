import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:phone_to_webcam/main.dart';
import 'package:phone_to_webcam/src/diffusion.dart';

class FausseDiffusion implements Diffusion {
  FausseDiffusion({this.derniers, this.lecture});

  /// Retarde la lecture des derniers réglages.
  final Future<void>? lecture;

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
  Future<ReglagesDiffusion?> derniersReglages() async {
    await lecture;
    return derniers;
  }

  @override
  Future<void> assombrir(bool actif) async => sombre = actif;

  final apercus = <(bool, bool)>[];

  @override
  Future<void> apercu(bool actif, {bool retenir = false}) async => apercus.add((actif, retenir));
}

void main() {
  testWidgets("l'écran principal affiche les réglages et le bouton Démarrer", (tester) async {
    await tester.pumpWidget(const PhoneToWebcamApp());
    await tester.pump();
    expect(find.text('Phone to Webcam'), findsOneWidget);
    expect(find.text('Arrière'), findsOneWidget);
    expect(find.text('720p'), findsOneWidget);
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

    EtatDiffusion connecte(String camera, int texture) => EtatDiffusion('connecte', {
      'pc': 'pc (127.0.0.1)',
      'largeur': 1920,
      'hauteur': 1080,
      'camera': camera,
      'texture': texture,
      'angle': 0,
    });
    d.evenements.add(connecte('avant', 7));
    await tester.pump();
    await tester.pump();
    expect(find.text('En direct'), findsOneWidget);
    expect(find.text('1920x1080, USB'), findsOneWidget);
    expect(tester.widget<Texture>(find.byType(Texture)).textureId, 7);

    // Changement de caméra sans arrêter : un seul à la fois, puis la nouvelle image.
    await tester.tap(find.byKey(const Key('changer-camera')));
    await tester.pump();
    expect(d.camera, 'arriere');
    expect(find.text('Changement de caméra'), findsOneWidget);
    d.camera = null;
    await tester.tap(find.byKey(const Key('changer-camera')), warnIfMissed: false);
    expect(d.camera, isNull);
    d.evenements.add(connecte('arriere', 8));
    await tester.pump();
    await tester.pump();
    expect(tester.widget<Texture>(find.byType(Texture)).textureId, 8);
    expect(find.text('Arrière'), findsOneWidget);

    // Aperçu masqué puis remontré, choix retenu.
    await tester.tap(find.byKey(const Key('apercu')));
    await tester.pump();
    expect(d.apercus.last, (false, true));
    expect(find.byType(Texture), findsNothing);
    expect(find.text('Aperçu masqué'), findsOneWidget);
    await tester.tap(find.byKey(const Key('apercu')));
    await tester.pump();
    expect(d.apercus.last, (true, true));
    expect(find.byType(Texture), findsOneWidget);

    // Téléphone à l'horizontale : tout tient, commandes comprises.
    tester.view.physicalSize = const Size(640, 360);
    await tester.pump();
    expect(tester.takeException(), isNull);
    expect(find.byType(Texture), findsOneWidget);
    tester.view.physicalSize = const Size(360, 640);
    await tester.pump();

    // Écran noir : un appui le rallume, une erreur aussi.
    await tester.tap(find.byKey(const Key('assombrir')));
    await tester.pump();
    expect(d.sombre, isTrue);
    expect(d.apercus.last, (false, false), reason: 'pas d\'aperçu derrière l\'écran noir');
    await tester.tap(find.byKey(const Key('ecran-sombre')));
    await tester.pump();
    expect(d.sombre, isFalse);
    expect(d.apercus.last, (true, false));
    await tester.tap(find.byKey(const Key('assombrir')));
    await tester.pump();
    d.evenements.add(const EtatDiffusion('erreur', {'message': 'caméra occupée'}));
    await tester.pump();
    await tester.pump();
    expect(d.sombre, isFalse);
    expect(find.text('caméra occupée'), findsOneWidget);
    expect(find.text('Démarrer'), findsOneWidget);
  });

  testWidgets('rouverte pendant une diffusion, garde les réglages pour la suivante', (tester) async {
    const derniers = ReglagesDiffusion(camera: 'arriere', largeur: 1920, hauteur: 1080, ips: 15, debit: 2000000);
    final lecture = Completer<void>();
    final d = FausseDiffusion(derniers: derniers, lecture: lecture.future);
    await tester.pumpWidget(PhoneToWebcamApp(diffusion: d));
    // La diffusion en cours s'annonce avant que les réglages soient lus.
    d.evenements.add(const EtatDiffusion('connecte', {'largeur': 1920, 'hauteur': 1080, 'camera': 'avant'}));
    await tester.pump();
    lecture.complete();
    await tester.pump();
    await tester.pump();
    expect(find.text('En direct'), findsOneWidget);
    expect(find.text('Avant'), findsOneWidget, reason: 'la caméra vient de la diffusion');

    // Arrêtée depuis la notification, puis relancée.
    d.evenements.add(const EtatDiffusion('arrete'));
    await tester.pump();
    await tester.pump();
    await tester.tap(find.byKey(const Key('bouton-diffusion')));
    await tester.pump();
    expect(d.demarree?.versMap(), {...derniers.versMap(), 'camera': 'avant'});
  });
}
