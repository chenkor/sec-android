<div align="center">

# SEC Android

Messagerie Nostr privée — coffre local, Tor intégré.

[![Stars](https://img.shields.io/github/stars/chenkor/sec-android)](https://github.com/chenkor/sec-android/stargazers)
[![Forks](https://img.shields.io/github/forks/chenkor/sec-android)](https://github.com/chenkor/sec-android/network/members)
[![Issues](https://img.shields.io/github/issues/chenkor/sec-android)](https://github.com/chenkor/sec-android/issues)
[![License](https://img.shields.io/badge/license-AGPL--3.0--or--later-blue)](./LICENSE)
[![Last commit](https://img.shields.io/github/last-commit/chenkor/sec-android)](https://github.com/chenkor/sec-android/commits/main)
[![Top language](https://img.shields.io/github/languages/top/chenkor/sec-android)](https://github.com/chenkor/sec-android)
[![Platform](https://img.shields.io/badge/platform-Android%208.0%2B%20(API%2026)-3DDC84)](#compilation)
[![Version](https://img.shields.io/badge/version-1.0.0--beta.10-informational)](#)

`com.sec.vault` · [SEC Desktop](https://github.com/chenkor/sec-desktop) (accès anticipé)

</div>

---

Client Android du produit **SEC** : messagerie Nostr sans compte central ni serveur propriétaire. Identité dans un coffre chiffré local. Trafic optionnellement via Tor embarqué. Repli Bluetooth P2P hors réseau IP.

Protocole : DMs **NIP-17** / gift-wrap **NIP-59**, chiffrement **NIP-44**. Interopérable avec [SEC Desktop](https://github.com/chenkor/sec-desktop) (accès anticipé ; même identité Nostr, canaux privés et DMs).

## Fonctionnalités

- **Coffre local** — identité scellée (mot de passe et/ou biométrie) ; pas d’ouverture automatique
- **DMs privés** — conversations 1:1 NIP-17, contenu NIP-44
- **Canaux privés** — invitation gift-wrap ; créer, inviter, accepter / refuser
- **Contacts** — QR SEC ou `npub`
- **Tor intégré** — Tor embarqué (Guardian Project) ; mode tor-only
- **Bluetooth P2P** — mesh RFCOMM lorsque le réseau IP est indisponible
- **Identités jetables** — un npub par cercle
- **Relays** — liste modifiable ; épinglage certificats TOFU
- **Audio** — messages vocaux (réseau IP uniquement)
- **Verrouillage** — auto-lock configurable ; activité exclue des récents système
- **Appareil** — pas de backup cloud Android ; cleartext HTTP interdit

## Prérequis

- JDK 17
- Android SDK (compile / target SDK 35)
- Appareil ou émulateur API 26+
- `adb` pour l’installation USB

## Compilation

```bat
build.bat
```

APK release signé (si `keystore.properties` est présent) :

- `SEC-release.apk`
- `dist\SEC-release.apk`

Build sans R8 :

```bat
build.bat fast
```

Gradle :

```bat
gradlew.bat assembleRelease
```

### Signature

`keystore.properties` (gitignoré) configure la signature release. Ne pas versionner :

- `keystore/`, `keystore.properties`, `*.jks`, `*.keystore`
- `local.properties`, `*.apk`, `*.aab`
- `app/build/`, `.gradle/`, `dist/`

Sans keystore local, le build release utilise la signature debug.

## Installation

```bat
install.bat
```

Installe via ADB le premier APK trouvé et lance `com.sec.vault`.

```bat
adb uninstall com.sec.vault
```

en cas de conflit de signature.

## Sécurité

- Coffre : `EncryptedSharedPreferences`, Keystore / PBKDF2-AES-GCM, biométrie
- Réseau : cleartext interdit ; Tor SOCKS / HTTP CONNECT embarqué
- Backup : `allowBackup=false`
- Relays : pinning TOFU
- UI : `excludeFromRecents`
- Pas de serveur SEC — uniquement les relays configurés

## Architecture

```
com.sec.vault
├── crypto/     Vault, Identity, cercles, Keystore
├── nostr/      Events, NIP-44, gift-wrap, relays, canaux
├── net/        EmbeddedTor, BluetoothMesh, VoiceIo
├── data/       LocalStore
└── ui/         Gate, Canaux, Messages, Scan, Profil
```

## Voir aussi

| Dépôt | Rôle |
| --- | --- |
| [sec-android](https://github.com/chenkor/sec-android) | Client Android (ce dépôt) |
| [sec-desktop](https://github.com/chenkor/sec-desktop) | Client Electron (Windows / Linux) — accès anticipé |

## Licence

[AGPL-3.0-or-later](./LICENSE)

## Crédits

Copyright © 2026 [chenkor](https://github.com/chenkor). Attribution requise dans les dérivés — voir [`CREDITS`](./CREDITS).

Tor : [Guardian Project](https://guardianproject.info/) (`tor-android`). Crypto : Acinq / Bouncy Castle. Protocole : [Nostr](https://github.com/nostr-protocol/nips).
