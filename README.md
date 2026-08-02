<div align="center">

# SEC

**Messagerie Nostr privée — coffre local, Tor intégré, hors contrôle.**

[![License: AGPL-3.0-or-later](https://img.shields.io/badge/License-AGPL--3.0--or--later-blue.svg)](./LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android%2026%2B-3DDC84.svg)](#compiler)
[![Package](https://img.shields.io/badge/Package-com.sec.vault-111111.svg)](#)
[![Version](https://img.shields.io/badge/Version-1.0.0--beta.10-informational.svg)](#)

`com.sec.vault` · Android 8.0+ · [Desktop companion](https://github.com/chenkor/sec-desktop)

</div>

---

## Pourquoi

SEC est une messagerie pour rester coordonné **sans compte central**, **sans serveur à toi**, et avec un **coffre chiffré sur l’appareil**.

Les messages privés passent par le protocole **Nostr** (DMs **NIP-17** / gift-wrap **NIP-59**, chiffrement **NIP-44**). Le réseau peut passer par **Tor intégré** (pas besoin d’Orbot). Si Wi‑Fi et données mobiles sont coupés, un repli **Bluetooth P2P** prend le relais pour les échanges locaux.

Compatible avec l’app bureau **SEC Desktop** (même identité Nostr, mêmes canaux privés et DMs).

## Fonctionnalités

Ce qui existe réellement dans l’app aujourd’hui :

| Domaine | Détail |
| --- | --- |
| **Coffre local** | Identité scellée sur l’appareil — porte crypto par mot de passe et/ou empreinte (biométrie). Pas d’ouverture automatique. |
| **DMs privés** | Conversations 1:1 NIP-17 — expéditeur masqué, contenu NIP-44. |
| **Canaux privés** | Canaux sur invitation (gift-wrap). Création, invitation, acceptation / refus. |
| **Scan / contacts** | QR SEC ou collage d’un `npub`. |
| **Tor intégré** | Tor embarqué (Guardian Project). Mode « Tor uniquement » possible. |
| **Bluetooth P2P** | Repli mesh RFCOMM quand le réseau IP est indisponible. |
| **Identités jetables** | Un npub par « cercle » — isolation volontaire des contextes. |
| **Relays** | Liste de relays modifiable ; épinglage certificats **TOFU**. |
| **Audio** | Messages vocaux (via Internet ; pas en mode BT). |
| **Verrouillage** | Auto-lock configurable ; activité exclue des récents système. |
| **Vie privée appareil** | Pas de backup cloud Android ; cleartext HTTP interdit. |

## Captures / parcours

```
Coffre → Canaux | Messages | Scan | Profil
                 └─ DM NIP-17 / canaux invite-only
                 └─ Tor · relays · cercles · BT
```

## Prérequis

- **JDK 17**
- **Android SDK** (compile / target SDK 35)
- Appareil ou émulateur **API 26+**
- Pour l’install USB : **adb** (Platform-Tools) + débogage USB

Sous Windows, les scripts `build.bat` / `install.bat` à la racine suffisent une fois le SDK en place.

## Compiler

```bat
build.bat
```

Produit un APK release signé (si `keystore.properties` est présent) :

- `SEC-release.apk`
- `dist\SEC-release.apk`

Build rapide sans R8 (itération) :

```bat
build.bat fast
```

Ou via Gradle directement :

```bat
gradlew.bat assembleRelease
```

### Signature release

Le projet lit `keystore.properties` (gitignoré) pour signer le release. **Ne committez jamais** :

- `keystore/`
- `keystore.properties`
- `*.jks` / `*.keystore`
- `local.properties`
- `*.apk` / `*.aab`
- `app/build/`, `.gradle/`, `dist/`

Sans keystore local, le build release tombe sur la config de signature debug.

## Installer

```bat
install.bat
```

Installe via ADB USB le premier APK trouvé (`SEC-release.apk`, `dist\`, ou sortie Gradle) et lance `com.sec.vault`.

```bat
adb uninstall com.sec.vault
```

si une ancienne signature bloque l’install.

## Sécurité & vie privée

Points concrets du code / manifeste — pas des promesses marketing :

- **Coffre** : `EncryptedSharedPreferences` + enveloppes Keystore / PBKDF2-AES-GCM / biométrie.
- **Réseau** : cleartext interdit (`usesCleartextTraffic=false`, network security config).
- **Backup** : `allowBackup=false` + règles d’extraction qui excluent les données.
- **Tor** : tunnel SOCKS / HTTP CONNECT dans l’APK ; option tor-only.
- **Relays** : pinning TOFU des certificats hôtes.
- **UI** : `excludeFromRecents` pour limiter l’empreinte dans le sélecteur de tâches.
- **Pas de serveur SEC** : les événements vont aux relays Nostr que tu configures.

Aucune messagerie n’est magique. Compromission de l’appareil, relays malveillants, métadonnées de transport et erreurs d’opsec restent des risques. Tor et le gift-wrap réduisent la surface — ils ne la suppriment pas.

## Architecture (aperçu)

```
com.sec.vault
├── crypto/     Vault, Identity, cercles, Keystore
├── nostr/      Events, NIP-44, gift-wrap, relays, canaux
├── net/        EmbeddedTor, BluetoothMesh, VoiceIo
├── data/       LocalStore (données scellées)
└── ui/         Gate, Canaux, Messages, Scan, Profil
```

## Projet lié

| Repo | Rôle |
| --- | --- |
| **[sec-android](https://github.com/chenkor/sec-android)** | App Android (ce dépôt) |
| **[sec-desktop](https://github.com/chenkor/sec-desktop)** | Client Electron Windows / Linux |

Même produit **SEC**, mêmes primitives Nostr — appaire via QR / npub entre téléphone et bureau.

## Licence

[AGPL-3.0-or-later](./LICENSE) — SPDX: `AGPL-3.0-or-later`.

Tu peux modifier et redistribuer librement sous AGPL. Si tu sers une version modifiée sur un réseau, tu dois en proposer le code source (AGPL §13).

## Crédits

Copyright © 2026 **chenkor** — [github.com/chenkor](https://github.com/chenkor)

**Règle de crédit (obligatoire)** : les dérivés distribués ou proposés en réseau doivent **conserver la mention « chenkor »** dans le README (ou doc équivalente), le fichier `CREDITS`, et tout écran À propos / crédits de l’UI. Voir [`CREDITS`](./CREDITS). Ajouter d’autres contributeurs à côté est bienvenu ; effacer ce crédit ne l’est pas.

Tor embarqué via [Guardian Project](https://guardianproject.info/) (`tor-android`). Cryptographie secp256k1 via Acinq / Bouncy Castle. Protocole [Nostr](https://github.com/nostr-protocol/nips).
