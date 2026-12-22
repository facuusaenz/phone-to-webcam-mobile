# Phone to Webcam Mobile

Application Flutter qui transforme le téléphone en webcam pour le PC. Elle filme, encode la vidéo
en H.264 avec l'encodeur matériel du téléphone et l'envoie au PC
([phone-to-webcam-desktop](https://github.com/facuusaenz/phone-to-webcam-desktop)) en Wi-Fi ou en USB.

> État : **premier jalon de la phase 1, Android seulement**. iOS arrive en phase 4.

## Architecture

- `lib/` : interface Flutter. `src/ui/ecran_diffusion.dart` : réglages avant la diffusion.
  `src/ui/scene.dart` : écran pendant la diffusion (aperçu, commandes, adresse IP).
  `src/ui/theme.dart` : couleurs, communes avec le PC.
- `android/app/src/main/kotlin/com/phonetowebcam/app/` : module natif Kotlin.
  Les images vidéo ne passent jamais par Dart.
  - `CaptureEncodeur.kt` : Camera2 vers l'encodeur H.264 matériel (MediaCodec, entrée par Surface).
  - `ApercuCamera.kt` : texture Flutter où la caméra dessine l'aperçu, sans passer par l'encodeur.
  - `ServiceDiffusion.kt` : service de premier plan qui porte la diffusion, avec sa notification.
  - `ServeurDiffusion.kt` : serveur TCP sur le port 47470, protocole Phone to Webcam v1.
  - `RegulateurDebit.kt` : baisse le débit quand le Wi-Fi ne suit pas, puis le remonte.
  - `AnnonceMdns.kt` : annonce `_phonetowebcam._tcp` pour la découverte automatique.
  - `Protocole.kt` : format des messages (identique au cœur Rust du PC).
  - `MainActivity.kt` : pont avec Flutter (canaux `phone_to_webcam/diffusion` et `phone_to_webcam/etat`).

Le protocole est décrit dans
[phone-to-webcam-desktop/docs/protocole.md](https://github.com/facuusaenz/phone-to-webcam-desktop/blob/main/docs/protocole.md).

## Compiler et installer

Prérequis : Flutter 3.50 ou plus récent, Android SDK (Android Studio), un téléphone Android 7 ou plus
avec le débogage USB activé.

```sh
flutter pub get
flutter run            # téléphone branché en USB
flutter build apk      # APK dans build/app/outputs/flutter-apk/
flutter test
```

## Utiliser

1. Ouvre Phone to Webcam, choisis la caméra et la résolution, appuie sur **Démarrer** (autorise la caméra).
2. Sur le PC, ouvre l'application Phone to Webcam et choisis le téléphone, en Wi-Fi ou en USB
   (ou lance `ptw-recepteur --chercher`, `--ip <adresse affichée>` ou `--usb`).

Les derniers réglages sont repris au lancement suivant. Pendant la diffusion, l'écran montre l'image
telle que le PC la reçoit ; **Aperçu** la masque ou la remontre sans toucher à la vidéo envoyée.
Le bouton de caméra passe de l'arrière à l'avant sans arrêter la diffusion. **Écran noir** éteint presque l'écran pour économiser la batterie ; un appui le rallume.

La diffusion continue quand on change d'application ou qu'on verrouille le téléphone. Une notification
le rappelle et permet de l'arrêter ; balayer l'application hors des applications récentes l'arrête aussi.
Tant que l'application est à l'écran, celui-ci reste allumé.
