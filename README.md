<p align="center"><img src="logo_512.png" width="160" alt="JossLink"></p>

# JossLink

**Séquenceur de boîte à rythme MIDI pour Android.** Programme tes rythmes sur le téléphone ou la tablette et pilote une vraie boîte à rythme (Roland TR-626, TR-8S, 909, Behringer RD-8, Korg Volca Beats…) par une interface USB-MIDI. Sans boîte à rythme branchée, l'appli joue elle-même les sons.

*English below.*

## Fonctions

- **Grille de 32 instruments** sur 4 pages de 8, jusqu'à 64 pas, accents (appui long), niveau par instrument.
- **Mode Song** : jusqu'à 32 séquences (intro, couplet, refrain…) enchaînées en blocs sur une ligne de temps, zoom à deux doigts, annulation, point de départ choisi sur la règle (calé sur la mesure).
- **Mode session et enchaînements** (comme les follow actions d'Ableton) : une séquence tourne en boucle, ou est jouée N fois puis enchaîne sur une autre (ou s'arrête).
- **Instruments par projet** : noms, notes et samples enregistrés avec chaque pattern / morceau ; « New » repart des instruments d'origine.
- **Piste audio** : place des fichiers WAV / MP3 en parallèle des séquences (playback, intro…).
- **Samples par instrument** : remplace un son par un fichier à toi, joué par le téléphone, ou par la boîte à rythme si elle est branchée.
- **Préréglages de machines** (notes MIDI de nombreuses boîtes à rythme) et kits enregistrables.
- **Import** de fichiers MIDI et de projets **Ableton Live (.als)**, avec optimisation du nombre de séquences.
- **Setlists** pour le live, enchaînement des morceaux sans blanc. Un réglage d'instrument (note, nom, sample, canal…) peut s'appliquer d'un coup à **toute la setlist**.
- **Gestionnaire de fichiers** (Load → Gérer les fichiers…) : supprimer setlists, morceaux et sons sans risque (ce qui sert encore est signalé).
- **[AblejossLink](https://github.com/Jean-Christophe79/AblejossLink)** (Mac) : convertit une setlist de projets Ableton Live en morceaux JossLink, piste audio et follow actions comprises, sans copier les projets sur le téléphone.
- **Footswitch MIDI** (MIDI learn) pour lancer / arrêter / changer de séquence ; les réglages s'enregistrent tout seuls dans le morceau, et Start / Stop peuvent servir pour toute la setlist.
- Interface en français, anglais, espagnol, allemand, italien, portugais (et « Josslinkais »), aide intégrée.

## Installer

Télécharge `JossLink.apk` dans les [Releases](../../releases) et ouvre-le sur ton appareil Android (6.0 ou plus récent). Il faut autoriser l'installation d'applications de sources inconnues.

Matériel pour piloter une boîte à rythme : une interface USB-MIDI (ou une boîte à rythme avec MIDI par USB) et, si besoin, un adaptateur USB-C OTG.

## Compiler

Aucune dépendance, pas de Gradle : seulement le SDK Android (build-tools, plateforme `android-34`) et un JDK.

```bash
./build.sh
```

Le script compile les ressources (aapt2), le Java (javac), le DEX (d8), puis signe l'APK (apksigner). Au premier lancement, il crée une clé de signature dans `keystore/` avec un mot de passe aléatoire dans `keystore/password`. Ce dossier n'est jamais publié : garde-le précieusement, il faut la même clé pour mettre à jour l'appli sans la désinstaller.

Variables utiles : `ANDROID_HOME` (SDK, par défaut `~/Library/Android/sdk`), `JAVA_HOME` (par défaut le JDK d'Android Studio), `JOSSLINK_KS_PASS` (mot de passe de la clé, à la place du fichier).

## Organisation du code

| Dossier | Contenu |
|---|---|
| `src/com/drumseq/app/` | Code Java de l'appli (interface, séquenceur, moteur audio, MIDI, imports) |
| `assets/help/` | Pages d'aide, une par langue |
| `assets/i18n/` | Traductions générées (ne pas modifier à la main) |
| `assets/samples/` | Sons intégrés |
| `tools/` | Outils de traduction : `i18n_keys.py` extrait les textes, `tools/i18n/<langue>.lines` contient les traductions, `i18n_build.py` génère `assets/i18n/` |
| `res/` | Icônes et nom de l'appli |

Les textes de l'interface sont écrits en français dans le code (`L.t("…")`) et servent de clé de traduction.

## Licence

[MIT](LICENSE)

---

## English

**MIDI drum machine sequencer for Android.** Program beats on your phone or tablet and drive a real drum machine over a USB-MIDI interface. With no drum machine connected, the app plays the sounds itself.

Features: 32-instrument step grid, song mode with arrangement timeline (up to 32 sequences, start point snapped to the bar), session mode with follow actions, per-project instruments, audio track (WAV/MP3), per-instrument samples, drum machine presets, MIDI and Ableton Live (.als) import, live setlists (instrument settings applied to the whole setlist in one go), file manager, MIDI footswitch (saved automatically, Start / Stop shared by the whole setlist), 7 languages. Companion Mac app [AblejossLink](https://github.com/Jean-Christophe79/AblejossLink) converts Ableton Live setlists into JossLink songs.

Install the APK from the [Releases](../../releases) page, or build it with `./build.sh` (Android SDK + JDK only, no Gradle, no dependencies). Licensed under [MIT](LICENSE).
