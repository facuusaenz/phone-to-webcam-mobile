import 'package:material_ui/material_ui.dart';

import '../diffusion.dart';
import 'theme.dart';

/// Écran de diffusion : l'image envoyée au centre, les commandes autour, comme une
/// application d'appareil photo. Toujours sombre, comme la zone vidéo du PC.
class SceneDiffusion extends StatelessWidget {
  const SceneDiffusion({
    super.key,
    required this.etat,
    required this.camera,
    required this.changement,
    required this.apercu,
    required this.adresses,
    required this.occupe,
    required this.surCamera,
    required this.surApercu,
    required this.surAssombrir,
    required this.surActualiser,
    required this.surArreter,
  });

  final EtatDiffusion etat;
  final String camera;

  /// La caméra est en train de changer : l'ancienne image n'existe plus.
  final bool changement;
  final bool apercu;
  final List<String> adresses;
  final bool occupe;
  final VoidCallback surCamera;
  final VoidCallback surApercu;
  final VoidCallback surAssombrir;
  final VoidCallback surActualiser;
  final VoidCallback surArreter;

  bool get _connecte => etat.etat == 'connecte';

  @override
  Widget build(BuildContext context) {
    return Theme(
      data: themeApplication(Brightness.dark),
      child: Scaffold(
        backgroundColor: couleurScene,
        body: SafeArea(
          child: LayoutBuilder(
            builder: (context, c) => c.maxWidth > c.maxHeight ? _paysage() : _portrait(),
          ),
        ),
      ),
    );
  }

  Widget _portrait() => Column(
    children: [
      Padding(padding: const EdgeInsets.fromLTRB(20, 16, 20, 12), child: _Bandeau(etat: etat)),
      Expanded(
        child: Center(
          child: SingleChildScrollView(
            padding: const EdgeInsets.symmetric(horizontal: 12),
            child: _connecte
                ? Column(
                    children: [
                      _cadre(),
                      if (apercu) const _ConseilOrientation(),
                    ],
                  )
                : _Attente(adresses: adresses, surActualiser: surActualiser),
          ),
        ),
      ),
      Padding(
        padding: const EdgeInsets.fromLTRB(20, 12, 20, 20),
        child: Row(mainAxisAlignment: MainAxisAlignment.spaceEvenly, children: _commandes()),
      ),
      Padding(padding: const EdgeInsets.fromLTRB(20, 0, 20, 16), child: _boutonArreter()),
    ],
  );

  Widget _paysage() => Row(
    children: [
      Expanded(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(12, 10, 0, 10),
          child: Column(
            children: [
              Padding(padding: const EdgeInsets.fromLTRB(8, 0, 8, 8), child: _Bandeau(etat: etat)),
              Expanded(
                child: Center(
                  child: _connecte
                      ? _cadre()
                      : SingleChildScrollView(child: _Attente(adresses: adresses, surActualiser: surActualiser)),
                ),
              ),
            ],
          ),
        ),
      ),
      SizedBox(
        width: 136,
        child: Center(
          child: SingleChildScrollView(
            padding: const EdgeInsets.symmetric(vertical: 10, horizontal: 12),
            child: Column(
              children: [
                for (final c in _commandes()) Padding(padding: const EdgeInsets.only(bottom: 10), child: c),
                _boutonArreter(),
              ],
            ),
          ),
        ),
      ),
    ],
  );

  List<Widget> _commandes() => [
    _Commande(
      key: const Key('apercu'),
      icone: apercu ? Icons.visibility : Icons.visibility_off,
      libelle: 'Aperçu',
      aide: apercu ? 'Masquer l\'aperçu' : 'Afficher l\'aperçu',
      actif: apercu,
      surAppui: surApercu,
    ),
    _Commande(
      key: const Key('changer-camera'),
      icone: Icons.cameraswitch,
      libelle: camera == 'avant' ? 'Avant' : 'Arrière',
      aide: camera == 'avant' ? 'Passer à la caméra arrière' : 'Passer à la caméra avant',
      surAppui: changement ? null : surCamera,
    ),
    _Commande(
      key: const Key('assombrir'),
      icone: Icons.dark_mode,
      libelle: 'Écran noir',
      aide: 'Assombrir l\'écran, la diffusion continue',
      surAppui: surAssombrir,
    ),
  ];

  Widget _boutonArreter() => FilledButton(
    key: const Key('bouton-diffusion'),
    onPressed: occupe ? null : surArreter,
    style: FilledButton.styleFrom(
      minimumSize: const Size.fromHeight(56),
      backgroundColor: const Color(0xFFC92A2E),
      foregroundColor: Colors.white,
      shape: const StadiumBorder(),
      textStyle: const TextStyle(fontSize: 17, fontWeight: FontWeight.w600),
    ),
    child: const Text('Arrêter'),
  );

  Widget _cadre() {
    final l = etat.detail['largeur'], h = etat.detail['hauteur'];
    final texture = etat.detail['texture'];
    final angle = etat.detail['angle'];
    return AspectRatio(
      aspectRatio: l is int && h is int && h > 0 ? l / h : 16 / 9,
      child: ClipRRect(
        borderRadius: BorderRadius.circular(14),
        child: ColoredBox(
          color: couleurSceneBarre,
          child: !apercu
              ? const _Message(
                  icone: Icons.visibility_off_outlined,
                  titre: 'Aperçu masqué',
                  detail: 'Le PC reçoit toujours la vidéo.',
                )
              : changement
              ? const _Message(titre: 'Changement de caméra')
              : texture is int
              ? RotatedBox(
                  // Montre l'image brute, exactement comme le PC la reçoit.
                  quarterTurns: angle is int ? -(angle ~/ 90) : 0,
                  child: Texture(key: const Key('texture-apercu'), textureId: texture),
                )
              : const _Message(
                  icone: Icons.videocam_outlined,
                  titre: 'Aperçu indisponible',
                  detail: 'Le PC reçoit la vidéo normalement.',
                ),
        ),
      ),
    );
  }
}

/// État à gauche, format et destination à droite.
class _Bandeau extends StatelessWidget {
  const _Bandeau({required this.etat});

  final EtatDiffusion etat;

  @override
  Widget build(BuildContext context) {
    final connecte = etat.etat == 'connecte';
    final d = etat.detail;
    // Par le câble, adb fait passer la connexion par l'adresse locale.
    final usb = '${d['pc']}'.contains('(127.0.0.1)');
    return Row(
      children: [
        Semantics(
          liveRegion: true,
          child: Container(
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 7),
            decoration: ShapeDecoration(
              shape: const StadiumBorder(),
              color: connecte ? const Color(0xFFC92A2E) : couleurSceneBarre,
            ),
            child: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                Container(
                  width: 8,
                  height: 8,
                  decoration: BoxDecoration(
                    color: connecte ? Colors.white : couleurAccentSombre,
                    shape: BoxShape.circle,
                  ),
                ),
                const SizedBox(width: 8),
                Text(
                  connecte ? 'En direct' : 'En attente du PC',
                  style: const TextStyle(color: Colors.white, fontWeight: FontWeight.w600),
                ),
              ],
            ),
          ),
        ),
        const SizedBox(width: 12),
        if (connecte)
          Expanded(
            child: Text(
              '${d['largeur']}x${d['hauteur']}, ${usb ? 'USB' : 'Wi-Fi'}',
              textAlign: TextAlign.end,
              overflow: TextOverflow.ellipsis,
              style: const TextStyle(color: couleurSceneTexteDoux),
            ),
          ),
      ],
    );
  }
}

/// Affiché seulement téléphone debout : c'est là que l'image arrive couchée sur le PC.
class _ConseilOrientation extends StatelessWidget {
  const _ConseilOrientation();

  @override
  Widget build(BuildContext context) => const Padding(
    padding: EdgeInsets.fromLTRB(12, 14, 12, 0),
    child: Text(
      'Le PC reçoit cette image. Si elle est couchée, tiens le téléphone à l\'horizontale '
      'ou utilise Rotation sur le PC.',
      textAlign: TextAlign.center,
      style: TextStyle(color: couleurSceneTexteDoux, fontSize: 13, height: 1.4),
    ),
  );
}

class _Message extends StatelessWidget {
  const _Message({this.icone, required this.titre, this.detail});

  /// Null : opération en cours.
  final IconData? icone;
  final String titre;
  final String? detail;

  @override
  Widget build(BuildContext context) => Center(
    child: Padding(
      padding: const EdgeInsets.all(16),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          if (icone != null)
            Icon(icone, size: 30, color: couleurSceneTexteDoux)
          else
            const SizedBox(width: 24, height: 24, child: CircularProgressIndicator(strokeWidth: 2)),
          const SizedBox(height: 12),
          Text(titre, style: const TextStyle(color: couleurSceneTexte, fontSize: 16, fontWeight: FontWeight.w600)),
          if (detail != null) ...[
            const SizedBox(height: 4),
            Text(detail!, textAlign: TextAlign.center, style: const TextStyle(color: couleurSceneTexteDoux)),
          ],
        ],
      ),
    ),
  );
}

/// Comment rejoindre ce téléphone depuis le PC.
class _Attente extends StatelessWidget {
  const _Attente({required this.adresses, required this.surActualiser});

  final List<String> adresses;
  final VoidCallback surActualiser;

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 16),
      child: Column(
        children: [
          const Text(
            'Ouvre Phone to Webcam sur le PC',
            textAlign: TextAlign.center,
            style: TextStyle(color: couleurSceneTexte, fontSize: 24, height: 1.25, fontWeight: FontWeight.w700),
          ),
          const SizedBox(height: 10),
          Text(
            adresses.isEmpty
                ? 'Pas de réseau. Connecte le téléphone au Wi-Fi, ou branche le câble et choisis USB sur le PC.'
                : 'Choisis ce téléphone dans la liste, en Wi-Fi ou en USB. S\'il n\'y est pas, saisis cette adresse :',
            textAlign: TextAlign.center,
            style: const TextStyle(color: couleurSceneTexteDoux, fontSize: 15, height: 1.4),
          ),
          const SizedBox(height: 16),
          for (final a in adresses)
            FittedBox(
              child: SelectableText(
                a,
                style: const TextStyle(
                  color: couleurAccentSombre,
                  fontSize: 36,
                  fontWeight: FontWeight.w600,
                  fontFeatures: [FontFeature.tabularFigures()],
                ),
              ),
            ),
          const SizedBox(height: 8),
          TextButton.icon(
            onPressed: surActualiser,
            icon: const Icon(Icons.refresh, size: 20),
            label: const Text('Actualiser l\'adresse'),
          ),
        ],
      ),
    );
  }
}

/// Bouton rond avec son libellé.
class _Commande extends StatelessWidget {
  const _Commande({
    super.key,
    required this.icone,
    required this.libelle,
    required this.aide,
    required this.surAppui,
    this.actif = false,
  });

  final IconData icone;
  final String libelle;
  final String aide;
  final bool actif;
  final VoidCallback? surAppui;

  @override
  Widget build(BuildContext context) {
    return Semantics(
      button: true,
      enabled: surAppui != null,
      label: aide,
      onTap: surAppui,
      excludeSemantics: true,
      child: InkWell(
        onTap: surAppui,
        borderRadius: BorderRadius.circular(16),
        child: Opacity(
          opacity: surAppui == null ? 0.4 : 1,
          child: SizedBox(
            width: 92,
            child: Column(
              children: [
                Container(
                  width: 60,
                  height: 60,
                  decoration: BoxDecoration(
                    shape: BoxShape.circle,
                    color: actif ? couleurAccentSombre : couleurSceneBarre,
                  ),
                  child: Icon(icone, size: 26, color: actif ? const Color(0xFF00302D) : couleurSceneTexte),
                ),
                const SizedBox(height: 6),
                Text(libelle, style: const TextStyle(color: couleurSceneTexte, fontSize: 13)),
              ],
            ),
          ),
        ),
      ),
    );
  }
}
