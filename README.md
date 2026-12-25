# FotoCraft für Android

[PhotoCraft](https://github.com/storytold/photocraft) auf einem Android-Tablet: dieselbe Oberfläche und derselbe Kern wie im Programm für den Computer, mit S Pen und Fingern bedient. Es ist ein privates, inoffizielles Projekt und nicht mit ArtCraft oder Storytold verbunden. Für Telefone ist es nicht gedacht.

## Bedienung

- **Stift:** malt mit Druck und Neigung. Der Knopf am Stift ist die rechte Maustaste, das Radierer-Ende radiert.
- **Finger:** ein Finger wirkt wie die Maus, zwei Finger zoomen, verschieben und drehen die Ansicht. Während der Stift benutzt wird, zählt die aufliegende Hand nicht.
- **Tastenleiste:** Shift, Strg und Alt zum Einrasten, dazu Rückgängig und Wiederholen. Sie lässt sich verschieben. Mit Alt wird zum Beispiel die Quelle des Kopierstempels gewählt.
- **Dateien:** Öffnen und Speichern arbeitet direkt mit den Dateien des Tablets. Dafür braucht die App den „Zugriff auf alle Dateien“.

Beim ersten Start steht die Oberfläche auf Deutsch, und Reparaturpinsel, Entfernen-Werkzeug, Kopierstempel, Weichzeichner, Scharfzeichner und Wischfinger nehmen auch die Ebenen darunter auf. So lässt sich auf einer leeren Ebene retuschieren.

## Aufbau

- `rust/`: startet PhotoCrafts Oberfläche auf Android. `shell.rs` stellt Dateien, Sicherung und Tastenleiste bereit, `input.rs` übersetzt Stift und Finger, `android.rs` spricht mit der App. `scripts/photocraft.sh` holt PhotoCraft in einem festen Stand nach `rust/photocraft/`.
- `rust/patches/`: zwei fremde Bibliotheken (`rfd`, `trash`), nur um Android ergänzt, und `photocraft.patch`: Änderungen an PhotoCraft, damit große Fotos mit dem Speicher eines Tablets auskommen
- `app/`: das Fenster, die Dateiauswahl und die Bildschirmtastatur in Kotlin
- `scripts/`: baut `rust/` für arm64 und holt die Übersetzungen. Gradle ruft es selbst auf.

## Bauen

Nötig sind JDK 17 oder neuer, das Android SDK 36, das NDK 29.0.14206865 und [rustup](https://rustup.rs).

```sh
./gradlew assembleRelease
```

Der erste Bau dauert eine halbe Stunde oder länger. Die APK liegt dann in `app/build/outputs/apk/release/`. Ohne eigene Signaturdaten wird sie mit dem Debug-Schlüssel signiert. Eigene Daten stehen in `signing.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) und gehören nicht ins Repository.

## Testen

```sh
bash scripts/photocraft.sh
(export CRAFT_I18N_DIR=$(bash scripts/translations.sh); cd rust && cargo test)
./gradlew testDebugUnitTest -x buildEngine
```

`cargo test` bedient die echte Oberfläche auf dem Computer (Linux mit Vulkan, zum Beispiel aus `mesa-vulkan-drivers`) so, wie es das Tablet tut: mit Stift und Fingern auf dem Bild. `FOTOCRAFT_SHOTS` nennt einen Ordner für Bilder des Fensters.

## Lizenz

PhotoCraft steht unter MIT oder Apache 2.0. Die Lizenztexte und Hinweise liegen in `app/src/main/assets/licenses/` und sind Teil der App.
