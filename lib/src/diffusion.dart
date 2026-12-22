import 'package:flutter/services.dart';

/// Réglages de diffusion envoyés au code natif.
class ReglagesDiffusion {
  const ReglagesDiffusion({
    this.camera = 'arriere',
    this.largeur = 1280,
    this.hauteur = 720,
    this.ips = 30,
    this.debit = 4000000,
    this.port = portParDefaut,
    this.apercu = true,
  });

  static const int portParDefaut = 47470;

  final String camera;
  final int largeur;
  final int hauteur;
  final int ips;
  final int debit;
  final int port;

  /// Montrer sur le téléphone la vidéo envoyée.
  final bool apercu;

  static ReglagesDiffusion depuis(Map<String, Object?> m) {
    const d = ReglagesDiffusion();
    int entier(String cle, int defaut) => m[cle] is int ? m[cle]! as int : defaut;
    return ReglagesDiffusion(
      camera: m['camera'] == 'avant' ? 'avant' : 'arriere',
      largeur: entier('largeur', d.largeur),
      hauteur: entier('hauteur', d.hauteur),
      ips: entier('ips', d.ips),
      debit: entier('debit', d.debit),
      port: entier('port', d.port),
      apercu: m['apercu'] != false,
    );
  }

  Map<String, Object> versMap() => {
        'camera': camera,
        'largeur': largeur,
        'hauteur': hauteur,
        'ips': ips,
        'debit': debit,
        'port': port,
        'apercu': apercu,
      };
}

/// État de la diffusion, remonté par le code natif.
class EtatDiffusion {
  const EtatDiffusion(this.etat, [this.detail = const {}]);

  /// "arrete", "attente", "connecte", "deconnecte" ou "erreur".
  final String etat;
  final Map<String, Object?> detail;

  static EtatDiffusion depuis(dynamic evenement) {
    final map = Map<String, Object?>.from(evenement as Map);
    return EtatDiffusion(map.remove('etat') as String? ?? 'arrete', map);
  }
}

/// Accès au module natif de capture, d'encodage et de réseau.
/// Les images vidéo ne passent jamais par Dart.
class Diffusion {
  static const _methodes = MethodChannel('phone_to_webcam/diffusion');
  static const _etats = EventChannel('phone_to_webcam/etat');

  Stream<EtatDiffusion> get etats =>
      _etats.receiveBroadcastStream().map(EtatDiffusion.depuis);

  Future<void> demarrer(ReglagesDiffusion r) =>
      _methodes.invokeMethod('demarrer', r.versMap());

  Future<void> arreter() => _methodes.invokeMethod('arreter');

  /// Passe à la caméra "arriere" ou "avant" sans arrêter la diffusion.
  Future<void> changerCamera(String camera) => _methodes.invokeMethod('changerCamera', camera);

  /// Réglages de la dernière diffusion, ou null s'il n'y en a pas encore eu.
  Future<ReglagesDiffusion?> derniersReglages() async {
    final m = await _methodes.invokeMapMethod<String, Object?>('derniersReglages');
    return m == null ? null : ReglagesDiffusion.depuis(m);
  }

  /// Baisse la luminosité au minimum pendant que l'écran est assombri.
  Future<void> assombrir(bool actif) => _methodes.invokeMethod('assombrir', actif);

  /// Montre ou cache l'aperçu sans toucher à la vidéo envoyée au PC.
  /// [retenir] : garder ce choix pour les prochaines diffusions.
  Future<void> apercu(bool actif, {bool retenir = false}) =>
      _methodes.invokeMethod('apercu', {'actif': actif, 'retenir': retenir});

  Future<List<String>> adresses() async {
    final liste = await _methodes.invokeListMethod<String>('adresses');
    return liste ?? const [];
  }
}
