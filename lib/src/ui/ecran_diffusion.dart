import 'dart:async';

import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';

import '../diffusion.dart';
import 'theme.dart';

/// Résolutions proposées : (libellé, largeur, hauteur, débit conseillé).
const _resolutions = [
  ('480p', 640, 480, 1500000),
  ('720p', 1280, 720, 4000000),
  ('1080p', 1920, 1080, 8000000),
];

/// Niveaux de qualité : (libellé, facteur appliqué au débit conseillé).
/// « Wi-Fi lent » divise le débit par deux pour les réseaux 2,4 GHz chargés.
const _qualites = [
  ('Wi-Fi lent', 0.5),
  ('Normale', 1.0),
  ('Haute', 1.5),
];

/// Écran unique : réglages avant la diffusion, puis état et adresse pendant.
/// Le bouton Démarrer / Arrêter reste toujours visible en bas.
class EcranDiffusion extends StatefulWidget {
  const EcranDiffusion({super.key, this.diffusion});

  final Diffusion? diffusion;

  @override
  State<EcranDiffusion> createState() => _EcranDiffusionState();
}

class _EcranDiffusionState extends State<EcranDiffusion> with WidgetsBindingObserver {
  late final Diffusion _diffusion = widget.diffusion ?? Diffusion();
  StreamSubscription<EtatDiffusion>? _abonnement;

  String _camera = 'arriere';
  int _resolution = 1; // 720p
  int _ips = 30;
  int _qualite = 1; // Normale
  EtatDiffusion _etat = const EtatDiffusion('arrete');
  List<String> _adresses = const [];
  bool _occupe = false;
  bool _sombre = false;

  bool get _enCours => _etat.etat != 'arrete' && _etat.etat != 'erreur';

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _abonnement = _diffusion.etats.listen(
      (e) {
        setState(() {
          _etat = e;
          // La caméra peut aussi être changée depuis le PC.
          final camera = e.detail['camera'];
          if (camera == 'arriere' || camera == 'avant') _camera = camera as String;
        });
        // Une erreur ou un arrêt ne doit pas rester caché derrière l'écran noir.
        if (!_enCours && _sombre) _assombrir(false);
      },
      onError: (Object _) {},
    );
    _reprendreReglages();
    _rafraichirAdresses();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _abonnement?.cancel();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    // Le Wi-Fi a pu changer pendant que l'application était en arrière-plan.
    if (state == AppLifecycleState.resumed) _rafraichirAdresses();
  }

  /// Appelle le code natif ; sans module natif (tests, iOS pas encore fait), ne fait rien.
  Future<T?> _natif<T>(Future<T> Function() appel) async {
    try {
      return await appel();
    } on PlatformException {
      return null;
    } on MissingPluginException {
      return null;
    }
  }

  Future<void> _reprendreReglages() async {
    final r = await _natif(_diffusion.derniersReglages);
    if (r == null || !mounted || _enCours) return;
    setState(() {
      _camera = r.camera;
      _ips = r.ips == 15 ? 15 : 30;
      final i = _resolutions.indexWhere((x) => x.$2 == r.largeur && x.$3 == r.hauteur);
      if (i >= 0) _resolution = i;
      final q = _qualites.indexWhere((x) => _debit(_resolution, _ips, x.$2) == r.debit);
      if (q >= 0) _qualite = q;
    });
  }

  static int _debit(int resolution, int ips, double facteur) =>
      (_resolutions[resolution].$4 * ips / 30 * facteur).round();

  Future<void> _rafraichirAdresses() async {
    final a = await _natif(_diffusion.adresses);
    if (a != null && mounted) setState(() => _adresses = a);
  }

  Future<void> _basculer() async {
    setState(() => _occupe = true);
    try {
      if (_enCours) {
        await _diffusion.arreter();
        if (mounted) setState(() => _etat = const EtatDiffusion('arrete'));
      } else {
        final r = _resolutions[_resolution];
        await _diffusion.demarrer(ReglagesDiffusion(
          camera: _camera,
          largeur: r.$2,
          hauteur: r.$3,
          ips: _ips,
          debit: _debit(_resolution, _ips, _qualites[_qualite].$2),
        ));
        await _rafraichirAdresses();
      }
    } on PlatformException catch (e) {
      if (mounted) setState(() => _etat = EtatDiffusion('erreur', {'message': e.message}));
    } finally {
      if (mounted) setState(() => _occupe = false);
    }
  }

  void _assombrir(bool actif) {
    setState(() => _sombre = actif);
    SystemChrome.setEnabledSystemUIMode(actif ? SystemUiMode.immersiveSticky : SystemUiMode.edgeToEdge);
    _natif(() => _diffusion.assombrir(actif));
  }

  void _choisirCamera(String camera) {
    setState(() => _camera = camera);
    // Pendant la diffusion, la vidéo reprend sur l'autre caméra sans couper.
    if (_enCours) _natif(() => _diffusion.changerCamera(camera));
  }

  @override
  Widget build(BuildContext context) {
    if (_sombre) return _EcranSombre(surReveil: () => _assombrir(false));
    final couleurs = Theme.of(context).colorScheme;
    return Scaffold(
      body: SafeArea(
        child: Column(
          children: [
            Expanded(
              child: ListView(
                padding: const EdgeInsets.fromLTRB(20, 20, 20, 24),
                children: [
                  Text(
                    'Phone to Webcam',
                    style: Theme.of(context).textTheme.titleMedium?.copyWith(color: couleurs.onSurfaceVariant),
                  ),
                  const SizedBox(height: 12),
                  _Etat(etat: _etat),
                  const SizedBox(height: 24),
                  if (_enCours) ..._pendant() else ..._avant(),
                ],
              ),
            ),
            const Divider(),
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 12, 20, 12),
              child: FilledButton.icon(
                key: const Key('bouton-diffusion'),
                onPressed: _occupe ? null : _basculer,
                icon: Icon(_enCours ? Icons.stop : Icons.videocam),
                label: Text(_enCours ? 'Arrêter' : 'Démarrer'),
                style: FilledButton.styleFrom(
                  minimumSize: const Size.fromHeight(56),
                  textStyle: const TextStyle(fontSize: 17, fontWeight: FontWeight.w600),
                  backgroundColor: _enCours ? couleurs.error : null,
                  foregroundColor: _enCours ? couleurs.onError : null,
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }

  Widget _choixCamera() => _Choix<String>(
    titre: 'Caméra',
    valeurs: const {'arriere': 'Arrière', 'avant': 'Avant'},
    icones: const {'arriere': Icons.camera_rear, 'avant': Icons.camera_front},
    choisie: _camera,
    surChoix: _choisirCamera,
  );

  List<Widget> _avant() => [
    _choixCamera(),
    _Choix<int>(
      titre: 'Résolution',
      valeurs: {for (final (i, r) in _resolutions.indexed) i: r.$1},
      choisie: _resolution,
      surChoix: (v) => setState(() => _resolution = v),
    ),
    _Choix<int>(
      titre: 'Images par seconde',
      valeurs: const {15: '15', 30: '30'},
      choisie: _ips,
      surChoix: (v) => setState(() => _ips = v),
    ),
    _Choix<int>(
      titre: 'Qualité',
      valeurs: {for (final (i, q) in _qualites.indexed) i: q.$1},
      choisie: _qualite,
      surChoix: (v) => setState(() => _qualite = v),
    ),
  ];

  List<Widget> _pendant() => [
    if (_etat.etat != 'connecte') ...[
      _Adresse(adresses: _adresses, surActualiser: _rafraichirAdresses),
      const SizedBox(height: 24),
    ],
    _choixCamera(),
    OutlinedButton.icon(
      key: const Key('assombrir'),
      onPressed: () => _assombrir(true),
      icon: const Icon(Icons.dark_mode_outlined),
      label: const Text('Assombrir l\'écran'),
      style: OutlinedButton.styleFrom(minimumSize: const Size.fromHeight(48)),
    ),
    const SizedBox(height: 8),
    Text(
      'La diffusion continue écran noir, avec moins de batterie et de chaleur. '
      'Elle s\'arrête si tu quittes l\'application.',
      style: Theme.of(context).textTheme.bodySmall?.copyWith(color: Theme.of(context).colorScheme.onSurfaceVariant),
    ),
  ];
}

/// Où en est la diffusion, en une phrase.
class _Etat extends StatelessWidget {
  const _Etat({required this.etat});

  final EtatDiffusion etat;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final couleurs = theme.colorScheme;
    final d = etat.detail;
    final (couleur, titre, detail) = switch (etat.etat) {
      'attente' || 'deconnecte' => (couleurs.primary, 'En attente du PC', 'La caméra démarrera dès que le PC se connecte.'),
      'connecte' => (
        couleurAntenne,
        'En direct',
        [
          // Par le câble, adb fait passer la connexion par l'adresse locale.
          'Vers ${'${d['pc'] ?? 'le PC'}'.replaceAll('(127.0.0.1)', '(USB)')}',
          if (d['largeur'] != null) '${d['largeur']}x${d['hauteur']}',
        ].join('\n'),
      ),
      'erreur' => (couleurs.error, 'Diffusion interrompue', '${d['message'] ?? 'Erreur inconnue'}'),
      _ => (couleurs.outline, 'Diffusion arrêtée', 'Choisis tes réglages puis appuie sur Démarrer.'),
    };
    return Semantics(
      liveRegion: true,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Container(width: 12, height: 12, decoration: BoxDecoration(color: couleur, shape: BoxShape.circle)),
              const SizedBox(width: 12),
              Expanded(
                child: Text(titre, style: theme.textTheme.headlineSmall?.copyWith(fontWeight: FontWeight.w700)),
              ),
            ],
          ),
          const SizedBox(height: 6),
          Text(
            detail,
            style: theme.textTheme.bodyLarge?.copyWith(
              color: etat.etat == 'erreur' ? couleurs.error : couleurs.onSurfaceVariant,
            ),
          ),
        ],
      ),
    );
  }
}

/// Comment rejoindre ce téléphone depuis le PC.
class _Adresse extends StatelessWidget {
  const _Adresse({required this.adresses, required this.surActualiser});

  final List<String> adresses;
  final VoidCallback surActualiser;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final couleurs = theme.colorScheme;
    return Container(
      padding: const EdgeInsets.fromLTRB(16, 8, 8, 16),
      decoration: BoxDecoration(
        border: Border.all(color: couleurs.outlineVariant),
        borderRadius: BorderRadius.circular(12),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(child: Text('Sur le PC, ouvre Phone to Webcam', style: theme.textTheme.titleSmall)),
              IconButton(tooltip: 'Actualiser l\'adresse', icon: const Icon(Icons.refresh), onPressed: surActualiser),
            ],
          ),
          Text(
            adresses.isEmpty
                ? 'Pas de réseau : connecte le téléphone au Wi-Fi, ou branche le câble et choisis USB sur le PC.'
                : 'Choisis ce téléphone dans la liste, en Wi-Fi ou en USB. S\'il n\'y est pas, saisis cette adresse :',
            style: theme.textTheme.bodyMedium?.copyWith(color: couleurs.onSurfaceVariant),
          ),
          for (final a in adresses)
            Padding(
              padding: const EdgeInsets.only(top: 8),
              child: SelectableText(
                a,
                style: theme.textTheme.headlineMedium?.copyWith(
                  fontWeight: FontWeight.w600,
                  fontFeatures: const [FontFeature.tabularFigures()],
                ),
              ),
            ),
        ],
      ),
    );
  }
}

/// Réglage à choix unique : un titre et des segments sur toute la largeur.
class _Choix<T> extends StatelessWidget {
  const _Choix({
    required this.titre,
    required this.valeurs,
    required this.choisie,
    required this.surChoix,
    this.icones = const {},
  });

  final String titre;
  final Map<T, String> valeurs;
  final Map<T, IconData> icones;
  final T choisie;
  final ValueChanged<T> surChoix;

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 20),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Text(titre, style: Theme.of(context).textTheme.titleSmall),
          const SizedBox(height: 8),
          SegmentedButton<T>(
            showSelectedIcon: false,
            style: const ButtonStyle(minimumSize: WidgetStatePropertyAll(Size(0, 48))),
            segments: [
              for (final MapEntry(:key, :value) in valeurs.entries)
                ButtonSegment(
                  value: key,
                  label: Text(value),
                  icon: icones.containsKey(key) ? Icon(icones[key]) : null,
                ),
            ],
            selected: {choisie},
            onSelectionChanged: (s) => surChoix(s.first),
          ),
        ],
      ),
    );
  }
}

/// Écran noir pendant la diffusion : un appui (ou le bouton retour) le rallume.
class _EcranSombre extends StatelessWidget {
  const _EcranSombre({required this.surReveil});

  final VoidCallback surReveil;

  @override
  Widget build(BuildContext context) {
    return PopScope(
      canPop: false,
      onPopInvokedWithResult: (_, _) => surReveil(),
      child: Semantics(
        button: true,
        label: 'Rallumer l\'écran',
        child: GestureDetector(
          key: const Key('ecran-sombre'),
          behavior: HitTestBehavior.opaque,
          onTap: surReveil,
          child: const Material(
            color: Colors.black,
            child: Center(
              child: Text(
                'Touche l\'écran pour le rallumer',
                style: TextStyle(color: Color(0xFF6B6B6B), fontSize: 14),
              ),
            ),
          ),
        ),
      ),
    );
  }
}
