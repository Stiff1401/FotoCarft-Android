# FotoCarft für Android

Eine Foto-App für Android-Tablets mit dem Kern von [PhotoCraft](https://github.com/storytold/photocraft) und einer eigenen Oberfläche für Touch. Sie ist ein privates, inoffizielles Projekt und nicht mit ArtCraft oder Storytold verbunden.

Version 0.3 öffnet Fotos (auch RAW, HEIC und PSD) und speichert das Ergebnis als neue Datei in `Bilder/FotoCarft`. Das Original bleibt unverändert. Sie kann:

- zuschneiden, geraderichten, drehen und spiegeln
- Licht, Farbe, Tonwerte und Kurven ändern
- schärfen, Rauschen verringern, Struktur, Klarheit und Dunst anpassen
- Flecken reparieren, Gegenstände entfernen, Stellen kopieren, rote Augen korrigieren, malen und radieren
- Motive, Himmel und beliebige Bereiche auswählen und nur dort Licht und Farbe ändern
- mit Ebenen, Masken, Mischmodi, Text und eingefügten Bildern arbeiten
- PSD-Dateien mit Ebenen öffnen und speichern
- jeden Schritt rückgängig machen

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

`FOTOCARFT_TEST_FILES` nennt einen Ordner mit eigenen Fotos für `cargo test`, die dann alle geöffnet, bearbeitet und gespeichert werden. `cargo run --release --example timing foto.jpg` misst die Geschwindigkeit des Kerns.

## Lizenz

PhotoCraft steht unter MIT oder Apache 2.0. Die Lizenztexte und Hinweise liegen in `app/src/main/assets/licenses/` und sind Teil der App.
