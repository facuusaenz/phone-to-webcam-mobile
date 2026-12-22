import 'dart:async';

import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';

import '../diffusion.dart';
import 'scene.dart';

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

/// Réglages avant la diffusion, puis [SceneDiffusion] pendant.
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
  bool _apercu = true;

  /// Changement de caméra demandé, pas encore confirmé par le code natif.
  bool _changement = false;

  bool get _enCours => _etat.etat != 'arrete' && _etat.etat != 'erreur';

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _abonnement = _diffusion.etats.listen(
      (e) {
        setState(() {
          _etat = e;
          _changement = false;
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
    // Inutile de dessiner un aperçu que personne ne voit.
    if (state == AppLifecycleState.resumed || state == AppLifecycleState.paused) {
      _reglerApercu(visible: state == AppLifecycleState.resumed);
    }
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
    if (r == null || !mounted) return;
    setState(() {
      _apercu = r.apercu;
      // Une diffusion peut déjà tourner en arrière-plan : elle dit elle-même sa caméra.
      if (!_enCours) _camera = r.camera;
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
          apercu: _apercu,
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
    _reglerApercu(visible: !actif);
  }

  /// La caméra dessine l'aperçu seulement s'il est voulu et visible.
  void _reglerApercu({required bool visible, bool retenir = false}) {
    if (_enCours) _natif(() => _diffusion.apercu(_apercu && visible, retenir: retenir));
  }

  void _basculerApercu() {
    setState(() => _apercu = !_apercu);
    _reglerApercu(visible: true, retenir: true);
  }

  void _choisirCamera(String camera) {
    setState(() {
      _camera = camera;
      _changement = _etat.etat == 'connecte';
    });
    // Pendant la diffusion, la vidéo reprend sur l'autre caméra sans couper la connexion.
    if (_enCours) _natif(() => _diffusion.changerCamera(camera));
  }

  @override
  Widget build(BuildContext context) {
    if (_sombre) return _EcranSombre(surReveil: () => _assombrir(false));
    if (_enCours) {
      return SceneDiffusion(
        etat: _etat,
        camera: _camera,
        changement: _changement,
        apercu: _apercu,
        adresses: _adresses,
        occupe: _occupe,
        surCamera: () => _choisirCamera(_camera == 'avant' ? 'arriere' : 'avant'),
        surApercu: _basculerApercu,
        surAssombrir: () => _assombrir(true),
        surActualiser: _rafraichirAdresses,
        surArreter: _basculer,
      );
    }
    final theme = Theme.of(context);
    final couleurs = theme.colorScheme;
    final erreur = _etat.etat == 'erreur';
    return Scaffold(
      body: SafeArea(
        child: Column(
          children: [
            Expanded(
              child: ListView(
                padding: const EdgeInsets.fromLTRB(20, 24, 20, 24),
                children: [
                  Text(
                    erreur ? 'Diffusion interrompue' : 'Phone to Webcam',
                    style: theme.textTheme.headlineMedium?.copyWith(fontWeight: FontWeight.w700),
                  ),
                  const SizedBox(height: 6),
                  Text(
                    erreur ? '${_etat.detail['message'] ?? 'Erreur inconnue'}' : 'Ton téléphone devient la webcam du PC.',
                    style: theme.textTheme.bodyLarge?.copyWith(
                      color: erreur ? couleurs.error : couleurs.onSurfaceVariant,
                    ),
                  ),
                  const SizedBox(height: 28),
                  Row(
                    children: [
                      for (final (cle, nom, icone) in const [
                        ('arriere', 'Arrière', Icons.camera_rear_outlined),
                        ('avant', 'Avant', Icons.camera_front_outlined),
                      ]) ...[
                        if (cle == 'avant') const SizedBox(width: 12),
                        Expanded(
                          child: _TuileCamera(
                            nom: nom,
                            icone: icone,
                            choisie: _camera == cle,
                            surChoix: () => _choisirCamera(cle),
                          ),
                        ),
                      ],
                    ],
                  ),
                  const SizedBox(height: 28),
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
                ],
              ),
            ),
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 8, 20, 16),
              child: FilledButton(
                key: const Key('bouton-diffusion'),
                onPressed: _occupe ? null : _basculer,
                style: FilledButton.styleFrom(
                  minimumSize: const Size.fromHeight(60),
                  shape: const StadiumBorder(),
                  textStyle: const TextStyle(fontSize: 18, fontWeight: FontWeight.w600),
                ),
                child: const Text('Démarrer'),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

/// Grande tuile pour choisir la caméra de départ.
class _TuileCamera extends StatelessWidget {
  const _TuileCamera({required this.nom, required this.icone, required this.choisie, required this.surChoix});

  final String nom;
  final IconData icone;
  final bool choisie;
  final VoidCallback surChoix;

  @override
  Widget build(BuildContext context) {
    final couleurs = Theme.of(context).colorScheme;
    final texte = choisie ? couleurs.onPrimary : couleurs.onSurface;
    return Semantics(
      button: true,
      selected: choisie,
      label: 'Caméra $nom',
      onTap: surChoix,
      excludeSemantics: true,
      child: Material(
        color: choisie ? couleurs.primary : couleurs.surfaceContainerHigh,
        borderRadius: BorderRadius.circular(18),
        clipBehavior: Clip.antiAlias,
        child: InkWell(
          onTap: surChoix,
          child: Padding(
            padding: const EdgeInsets.all(16),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Icon(icone, size: 34, color: texte),
                const SizedBox(height: 22),
                Text(nom, style: TextStyle(color: texte, fontSize: 17, fontWeight: FontWeight.w600)),
              ],
            ),
          ),
        ),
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
  });

  final String titre;
  final Map<T, String> valeurs;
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
                ButtonSegment(value: key, label: Text(value)),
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
