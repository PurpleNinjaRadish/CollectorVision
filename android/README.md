# SortScan (Android)

Scans Magic: The Gathering cards with the phone camera, recognizes them fully offline with
CollectorVision's Cornelius (corner finder) and Milo (card matcher) models, and exports the list
for Moxfield, ManaBox, Archidekt, Deckbox, MythicHub / Mythic Tools, EchoMTG and other collection sites.

## Install

Each push to the `android-app` branch builds an APK on GitHub Actions and publishes it as a
pre-release named `SortScan 0.1.N`. Open the Releases page on your phone, download the newest
`.apk`, and open it to install.

All builds are signed with the same key (`app/sortscan-debug.keystore`, a throwaway key for
personal builds), so new versions install over old ones and keep your scanned list.

## First run

The app downloads the CollectorVision card catalog once (about 36 MB). After that, recognition
needs no internet. Scryfall is used only to fill in set names, prices and TCGplayer IDs when online.

## Exports

| Destination | File | How it matches |
| --- | --- | --- |
| Moxfield | Moxfield CSV (Count, Name, Edition, Collector Number...) | Set code + collector number |
| ManaBox, MythicHub / Mythic Tools | ManaBox CSV | Scryfall ID |
| Archidekt | CSV with Scryfall ID | Scryfall ID |
| Deckbox | Deckbox CSV | Set name + card number |
| EchoMTG, Cardsphere, CardNexus, others | Generic CSV with Scryfall ID | Scryfall ID |
| Paste boxes | `1 Name (SET) 123 *F*` text list | Set code + number |

None of these sites offers a public API for adding cards from another app, so SortScan hands
each one the file its own importer reads.

## Build locally

Requires JDK 17 and the Android SDK: `gradle -p android assembleRelease`. The ONNX models are
copied from `collector_vision/weights` at build time.
