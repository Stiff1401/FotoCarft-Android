# FotoCarft für Android

Eine Foto-App für Android-Tablets mit dem Kern von [PhotoCraft](https://github.com/storytold/photocraft) und einer eigenen Oberfläche für Touch. Sie ist ein privates, inoffizielles Projekt und nicht mit ArtCraft oder Storytold verbunden.

Version 0.1 öffnet ein Foto, ändert Helligkeit und Kontrast und speichert das Ergebnis als neue Datei in `Bilder/FotoCarft`. Das Original bleibt unverändert.

## Aufbau

- `rust/`: bindet den PhotoCraft-Kern ein, auf einen festen Commit gesetzt, und macht ihn für Kotlin nutzbar
- `app/`: die Android-App in Kotlin mit Jetpack Compose
- `scripts/build-engine.sh`: baut den Kern für arm64. Gradle ruft es selbst auf.

## Bauen

Nötig sind JDK 17 oder neuer, das Android SDK 36, das NDK 29.0.14206865 und [rustup](https://rustup.rs).

```sh
./gradlew assembleRelease
```

Die APK liegt dann in `app/build/outputs/apk/release/`. Ohne eigene Signaturdaten wird sie mit dem Debug-Schlüssel signiert. Eigene Daten stehen in `signing.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) und gehören nicht ins Repository.

## Testen

```sh
(cd rust && cargo test && cargo build)
./gradlew testDebugUnitTest -x buildEngine
```

Die App-Tests laufen auf dem Computer mit dem echten Kern, den `cargo build` dafür baut. `FOTOCARFT_TEST_PHOTO` nennt ein eigenes Testfoto, `FOTOCARFT_SCREENSHOTS` einen Ordner für Bildschirmfotos.

## Lizenz

PhotoCraft steht unter MIT oder Apache 2.0. Die Lizenztexte und Hinweise liegen in `app/src/main/assets/licenses/` und sind Teil der App.
