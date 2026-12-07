import 'dart:async';

import 'package:material_ui/material_ui.dart';
import 'package:flutter/services.dart';

import 'src/diffusion.dart';

void main() => runApp(const PhoneToWebcamApp());

class PhoneToWebcamApp extends StatelessWidget {
  const PhoneToWebcamApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Phone to Webcam',
      theme: ThemeData(colorSchemeSeed: Colors.teal, useMaterial3: true),
      darkTheme: ThemeData(
        colorSchemeSeed: Colors.teal,
        brightness: Brightness.dark,
        useMaterial3: true,
      ),
      home: const EcranDiffusion(),
    );
  }
}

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

class EcranDiffusion extends StatefulWidget {
  const EcranDiffusion({super.key, this.diffusion});

  /// Injectable pour les tests.
  final Diffusion? diffusion;

  @override
  State<EcranDiffusion> createState() => _EcranDiffusionState();
}

class _EcranDiffusionState extends State<EcranDiffusion> {
  late final Diffusion _diffusion = widget.diffusion ?? Diffusion();
  StreamSubscription<EtatDiffusion>? _abonnement;

  String _camera = 'arriere';
  int _resolution = 1; // 720p
  int _ips = 30;
  int _qualite = 1; // Normale
  EtatDiffusion _etat = const EtatDiffusion('arrete');
  List<String> _adresses = const [];
  bool _occupe = false;

  bool get _enCours => _etat.etat != 'arrete' && _etat.etat != 'erreur';

  @override
  void initState() {
    super.initState();
    _abonnement = _diffusion.etats.listen(
      (e) => setState(() {
        _etat = e;
        // La caméra peut aussi être changée depuis le PC.
        final camera = e.detail['camera'];
        if (camera == 'arriere' || camera == 'avant') _camera = camera as String;
      }),
      onError: (Object _) {},
    );
    _rafraichirAdresses();
  }

  @override
  void dispose() {
    _abonnement?.cancel();
    super.dispose();
  }

  Future<void> _rafraichirAdresses() async {
    try {
      final a = await _diffusion.adresses();
      if (mounted) setState(() => _adresses = a);
    } on PlatformException {
      // Pas bloquant : l'utilisateur peut toujours passer par l'USB.
    } on MissingPluginException {
      // Plateforme sans module natif (tests, iOS pas encore fait).
    }
  }

  Future<void> _basculer() async {
    setState(() => _occupe = true);
    try {
      if (_enCours) {
        await _diffusion.arreter();
        setState(() => _etat = const EtatDiffusion('arrete'));
      } else {
        final r = _resolutions[_resolution];
        await _diffusion.demarrer(ReglagesDiffusion(
          camera: _camera,
          largeur: r.$2,
          hauteur: r.$3,
          ips: _ips,
          debit: (r.$4 * _ips / 30 * _qualites[_qualite].$2).round(),
        ));
        await _rafraichirAdresses();
      }
    } on PlatformException catch (e) {
      setState(() => _etat = EtatDiffusion('erreur', {'message': e.message}));
    } finally {
      if (mounted) setState(() => _occupe = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Scaffold(
      appBar: AppBar(title: const Text('Phone to Webcam')),
      body: SafeArea(
        child: ListView(
          padding: const EdgeInsets.all(16),
          children: [
            _CarteEtat(etat: _etat, adresses: _adresses, port: ReglagesDiffusion.portParDefaut),
            const SizedBox(height: 16),
            Text('Caméra', style: theme.textTheme.titleSmall),
            const SizedBox(height: 8),
            SegmentedButton<String>(
              segments: const [
                ButtonSegment(value: 'arriere', label: Text('Arrière'), icon: Icon(Icons.camera_rear)),
                ButtonSegment(value: 'avant', label: Text('Avant'), icon: Icon(Icons.camera_front)),
              ],
              selected: {_camera},
              // Changeable pendant la diffusion : la vidéo reprend sur l'autre caméra.
              onSelectionChanged: (s) {
                setState(() => _camera = s.first);
                if (_enCours) _diffusion.changerCamera(s.first);
              },
            ),
            const SizedBox(height: 16),
            Text('Résolution', style: theme.textTheme.titleSmall),
            const SizedBox(height: 8),
            SegmentedButton<int>(
              segments: [
                for (var i = 0; i < _resolutions.length; i++)
                  ButtonSegment(value: i, label: Text(_resolutions[i].$1)),
              ],
              selected: {_resolution},
              onSelectionChanged: _enCours ? null : (s) => setState(() => _resolution = s.first),
            ),
            const SizedBox(height: 16),
            Text('Images par seconde', style: theme.textTheme.titleSmall),
            const SizedBox(height: 8),
            SegmentedButton<int>(
              segments: const [
                ButtonSegment(value: 15, label: Text('15')),
                ButtonSegment(value: 30, label: Text('30')),
              ],
              selected: {_ips},
              onSelectionChanged: _enCours ? null : (s) => setState(() => _ips = s.first),
            ),
            const SizedBox(height: 16),
            Text('Qualité', style: theme.textTheme.titleSmall),
            const SizedBox(height: 8),
            SegmentedButton<int>(
              segments: [
                for (var i = 0; i < _qualites.length; i++)
                  ButtonSegment(value: i, label: Text(_qualites[i].$1)),
              ],
              selected: {_qualite},
              onSelectionChanged: _enCours ? null : (s) => setState(() => _qualite = s.first),
            ),
            const SizedBox(height: 24),
            FilledButton.icon(
              key: const Key('bouton-diffusion'),
              onPressed: _occupe ? null : _basculer,
              icon: Icon(_enCours ? Icons.stop : Icons.videocam),
              label: Text(_enCours ? 'Arrêter' : 'Démarrer'),
              style: FilledButton.styleFrom(minimumSize: const Size.fromHeight(56)),
            ),
            const SizedBox(height: 24),
            const _AideConnexion(),
          ],
        ),
      ),
    );
  }
}

class _CarteEtat extends StatelessWidget {
  const _CarteEtat({required this.etat, required this.adresses, required this.port});

  final EtatDiffusion etat;
  final List<String> adresses;
  final int port;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final (icone, titre, couleur) = switch (etat.etat) {
      'attente' || 'deconnecte' => (Icons.wifi_tethering, 'En attente du PC', theme.colorScheme.primary),
      'connecte' => (Icons.videocam, 'Diffusion vers ${etat.detail['pc'] ?? 'le PC'}', Colors.green),
      'erreur' => (Icons.error_outline, 'Erreur', theme.colorScheme.error),
      _ => (Icons.videocam_off, 'Diffusion arrêtée', theme.colorScheme.outline),
    };
    final message = etat.detail['message'];
    final largeur = etat.detail['largeur'];
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(children: [
              Icon(icone, color: couleur),
              const SizedBox(width: 8),
              Expanded(child: Text(titre, style: theme.textTheme.titleMedium)),
            ]),
            if (message != null) ...[
              const SizedBox(height: 8),
              Text('$message', style: TextStyle(color: theme.colorScheme.error)),
            ],
            if (largeur != null) ...[
              const SizedBox(height: 8),
              Text('$largeur x ${etat.detail['hauteur']}, caméra ${etat.detail['camera']}'),
            ],
            const SizedBox(height: 12),
            Text('Adresse Wi-Fi à saisir sur le PC', style: theme.textTheme.labelMedium),
            const SizedBox(height: 4),
            if (adresses.isEmpty)
              const Text('Aucune adresse : connecte le téléphone au Wi-Fi ou utilise l\'USB.')
            else
              for (final a in adresses)
                SelectableText('$a  (port $port)', style: theme.textTheme.headlineSmall),
          ],
        ),
      ),
    );
  }
}

class _AideConnexion extends StatelessWidget {
  const _AideConnexion();

  @override
  Widget build(BuildContext context) {
    return const ExpansionTile(
      title: Text('Comment se connecter ?'),
      childrenPadding: EdgeInsets.symmetric(horizontal: 16, vertical: 8),
      expandedCrossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text('Wi-Fi : le PC et le téléphone sur le même réseau. Sur le PC, lance '
            'ptw-recepteur --chercher, ou --ip suivi de l\'adresse ci-dessus.'),
        SizedBox(height: 8),
        Text('USB : active le débogage USB dans les options pour les développeurs, '
            'branche le câble, accepte l\'autorisation, puis lance ptw-recepteur --usb.'),
      ],
    );
  }
}
