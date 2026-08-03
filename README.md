<div align="center">

# SEC Android

Private Nostr messaging — local vault, built-in Tor.

[![Stars](https://img.shields.io/github/stars/chenkor/sec-android)](https://github.com/chenkor/sec-android/stargazers)
[![Forks](https://img.shields.io/github/forks/chenkor/sec-android)](https://github.com/chenkor/sec-android/network/members)
[![Issues](https://img.shields.io/github/issues/chenkor/sec-android)](https://github.com/chenkor/sec-android/issues)
[![License](https://img.shields.io/badge/license-AGPL--3.0--or--later-blue)](./LICENSE)
[![Last commit](https://img.shields.io/github/last-commit/chenkor/sec-android)](https://github.com/chenkor/sec-android/commits/main)
[![Top language](https://img.shields.io/github/languages/top/chenkor/sec-android)](https://github.com/chenkor/sec-android)
[![Platform](https://img.shields.io/badge/platform-Android%208.0%2B%20(API%2026)-3DDC84)](#build)
[![Version](https://img.shields.io/badge/version-1.0.0--beta.12-informational)](#)

`com.sec.vault` · [SEC Desktop](https://github.com/chenkor/sec-desktop) (early access)

</div>

---

Android client for the **SEC** product: Nostr messaging with no central account and no proprietary server. Identity lives in a local encrypted vault. Traffic can optionally go through embedded Tor. Bluetooth P2P fallback when IP networking is unavailable.

Protocol: **NIP-17** DMs / **NIP-59** gift-wrap, **NIP-44** encryption. Interoperable with [SEC Desktop](https://github.com/chenkor/sec-desktop) (early access; same Nostr identity, private channels and DMs).

## Features

- **Local vault** — sealed identity (password and/or biometrics); no automatic unlock
- **Private DMs** — 1:1 NIP-17 conversations, NIP-44 content
- **Private channels** — gift-wrap invite; create, invite, accept / decline
- **Contacts** — SEC QR or `npub`
- **Built-in Tor** — embedded Tor (Guardian Project); tor-only mode
- **Bluetooth P2P** — RFCOMM mesh when IP networking is unavailable
- **Disposable identities** — one npub per circle
- **Relays** — editable list; TOFU certificate pinning
- **Audio** — voice messages (IP network only)
- **Locking** — configurable auto-lock; activity excluded from system recents
- **Device** — no Android cloud backup; cleartext HTTP forbidden

## Requirements

- JDK 17
- Android SDK (compile / target SDK 35)
- Device or emulator API 26+
- `adb` for USB install

## Build

```bat
build.bat
```

Signed release APK (if `keystore.properties` is present):

- `SEC-release.apk`
- `dist\SEC-release.apk`

Build without R8:

```bat
build.bat fast
```

Gradle:

```bat
gradlew.bat assembleRelease
```

### Signing

`keystore.properties` (gitignored) configures release signing. Do not commit:

- `keystore/`, `keystore.properties`, `*.jks`, `*.keystore`
- `local.properties`, `*.apk`, `*.aab`
- `app/build/`, `.gradle/`, `dist/`

Without a local keystore, the release build uses the debug signature.

## Install

```bat
install.bat
```

Installs via ADB the first APK found and launches `com.sec.vault`.

```bat
adb uninstall com.sec.vault
```

if there is a signature conflict.

## Security

- Vault: `EncryptedSharedPreferences`, Keystore / PBKDF2-AES-GCM, biometrics
- Network: cleartext forbidden; embedded Tor SOCKS / HTTP CONNECT
- Backup: `allowBackup=false`
- Relays: TOFU pinning
- UI: `excludeFromRecents`
- No SEC server — only the configured relays

## Architecture

```
com.sec.vault
├── crypto/     Vault, Identity, circles, Keystore
├── nostr/      Events, NIP-44, gift-wrap, relays, channels
├── net/        EmbeddedTor, BluetoothMesh, VoiceIo
├── data/       LocalStore
└── ui/         Gate, Channels, Messages, Scan, Profile
```

## See also

| Repository | Role |
| --- | --- |
| [sec-android](https://github.com/chenkor/sec-android) | Android client (this repository) |
| [sec-desktop](https://github.com/chenkor/sec-desktop) | Electron client (Windows / Linux) — early access |

## License

[AGPL-3.0-or-later](./LICENSE)

## Credits

See [`credits.txt`](./credits.txt).

Tor: [Guardian Project](https://guardianproject.info/) (`tor-android`). Crypto: Acinq / Bouncy Castle. Protocol: [Nostr](https://github.com/nostr-protocol/nips).
