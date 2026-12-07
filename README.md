# Phone to Webcam Mobile

Application Flutter qui transforme le téléphone en webcam pour le PC. Elle filme, encode la vidéo
en H.264 avec l'encodeur matériel du téléphone et l'envoie au PC
([phone-to-webcam-desktop](https://github.com/facuusaenz/phone-to-webcam-desktop)) en Wi-Fi ou en USB.

> État : **premier jalon de la phase 1, Android seulement**. iOS arrive en phase 4.

## Architecture

- `lib/` : interface Flutter (choix de la caméra, de la résolution, des images par seconde,
  affichage de l'adresse IP et de l'état de la connexion).
- `android/app/src/main/kotlin/com/phonetowebcam/app/` : module natif Kotlin.
  Les images vidéo ne passent jamais par Dart.
  - `CaptureEncodeur.kt` : Camera2 vers l'encodeur H.264 matériel (MediaCodec, entrée par Surface).
  - `ServeurDiffusion.kt` : serveur TCP sur le port 47470, protocole Phone to Webcam v1.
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
2. Sur le PC, lance `ptw-recepteur --chercher` (Wi-Fi), `--ip <adresse affichée>` ou `--usb`.

L'écran reste allumé pendant la diffusion : pour l'instant la diffusion s'arrête si
l'application passe en arrière-plan (un service de premier plan est prévu).
