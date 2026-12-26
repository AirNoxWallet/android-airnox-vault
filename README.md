# AirNox Vault

AirNox Vault is part of AirNox Wallet an Android app, air-gapped offline signer, that keeps the keys of crypto wallets on a phone
and signs with them for the AirNox Wallet desktop app (https://airnox.app). It
has no Internet permission: the phone and the desktop exchange messages over
Bluetooth LE, QR codes or NFC, and the desktop sends the signed transactions to
the networks.


## What is published and what is not

Published: the Kotlin code, the resources, the unit tests that need no device,
and the data files.

Not published: the C++ source of `libairnox_vault.so`, the native library in
`app/src/main/jniLibs/`. That library does the cryptography: the recovery
phrase, key derivation, the sealing of keys under the password, the encrypted
session with the desktop, the decoding of transactions and the signatures. So
this repository does not let you check or rebuild that part.

- The library files are the ones inside our signed APKs, byte for byte.
  "Comparing with our APK" below shows how to check that.
- An APK you build yourself is not equal to ours byte for byte, and it carries
  your signature instead of ours.

## What the app does

- It creates a wallet or imports one: a BIP-39 phrase of 12 to 24 words, a TON
  phrase of 24 words, or a raw HD seed.
- It seals the seed twice: under a password (Argon2id, in the native library),
  then under an AES-256-GCM key of the Android Keystore that only secure
  hardware may hold (StrongBox if the phone has it, otherwise the TEE). A phone
  without a screen lock or without such hardware cannot store a wallet.
- It pairs with a desktop. Both screens show the same short code, a person
  compares them, and the two devices keep each other's public key. Later
  sessions are encrypted and authenticated with those keys.
- It signs transactions and messages on Ethereum and other EVM networks,
  Bitcoin, TRON, Solana, Sui and TON. For each request it decodes the bytes it
  is about to sign and shows what it found; what it cannot decode it says it
  cannot. A transaction it cannot decode is signed only after you tick a box
  that says so. Of EIP-712 messages it signs only Permit and one-token Permit2.
- It shows an address it derived itself, to compare with the one on the desktop.
- It keeps an address book for each wallet: other people's addresses under a name, typed in or read from a QR
  code. The book is sealed like the wallet's other data.
- It keeps a journal of what was signed, refused, paired and changed.

It does not show balances, build transactions or send them.

## Words used in the code

| Word                         | Meaning |
|------------------------------| --- |
| the core, the native library | `libairnox_vault.so` |
| AirGap V1                    | the protocol between the phone and the desktop, the same over Bluetooth, QR and NFC |
| SAS                          | the short code both screens show during pairing |
| SWKS                         | the format of a seed sealed under the password |
| cold, hot                    | a cold wallet opens only when it is asked for; hot wallets open with the app |
| URN                          | an address or a path written in the MHDA format (https://github.com/censync/mhda) |
| hh                           | Humanized Hash, the picture and the short tag drawn from an address (https://github.com/censync/hh-kotlin) |

## Where things are

The code is in `app/src/main/java/app/airnox/vault/`.

| Package | Role |
| --- | --- |
| `crypto` | Kotlin side of the native library: keys, seeds, the device identity |
| `wallet` | storing, opening and deleting wallets, their addresses and contacts |
| `transport` | the session with the desktop over Bluetooth LE, QR and NFC |
| `device` | pairing, the list of paired desktops, the one live session |
| `chain` | names of networks and tokens, the address picture |
| `journal` | the journal and its encrypted storage |
| `qr` | drawing QR codes |
| `data` | settings |
| `ui` | the screens |
| `text`, `diag` | texts shown to a person, the debug log |

`data/` holds the lists the build turns into Kotlin tables: `chains.json` (the
networks of the app), `networks.json` (names of networks) and `tokens.json` (the
token contracts the app calls verified). The last two are copies of the files in
https://github.com/AirNoxWallet/common.

## Building

You need JDK 17 or newer and the Android SDK with platform 35. The NDK is not
needed. Put the path of the SDK into `local.properties` (`sdk.dir=...`) or into
`ANDROID_HOME`.

```sh
./gradlew assembleDebug      # an APK signed with your debug key
./gradlew testDebugUnitTest  # the unit tests
./gradlew assembleRelease    # arm64-v8a and x86_64, not signed
./gradlew assembleRelease -PvaultAbi=armeabi-v7a   # 32-bit phones, not signed
```

The APKs are written to `app/build/outputs/apk/`.

Android does not install your build over ours, or ours over yours, because the
signatures differ. Removing the installed app deletes its wallets for good:
have the recovery phrases first.

## Our APKs

They are on https://airnox.app/download/airnox-vault and on this repository's
Releases page.

| File | For |
| --- | --- |
| `airnox-vault-0.9.5.apk` | Android 9 and newer, 64-bit |
| `airnox-vault-0.9.5-arm32.apk` | Android 9 and newer, 32-bit. We have not run this file on a device yet. |

Both are signed with one certificate. Its SHA-256 is

```
B2:92:AF:D1:01:7E:C4:96:05:0E:28:2B:A7:0C:BC:84:41:CC:5A:7C:1F:12:62:56:28:13:60:E9:B6:91:4C:5F
```

and `apksigner verify --print-certs airnox-vault-0.9.5.apk` prints it.

### Comparing with our APK

The native library in our APK is the file in this repository:

```sh
unzip -p airnox-vault-0.9.5.apk lib/arm64-v8a/libairnox_vault.so | sha256sum
sha256sum app/src/main/jniLibs/arm64-v8a/libairnox_vault.so
```

`classes.dex` and some compiled XML files of your own build will differ from
ours. The comments were shortened for publication, and the compiler writes line
numbers, and keys that follow from them, into its output.

## Security

How to report a vulnerability: `SECURITY.md`.

## License

Apache-2.0 (`LICENSE`). Third-party code and its licences:
`THIRD_PARTY_NOTICES`. The licence does not cover the AirNox name and logo, or
the logos of the networks, which belong to their owners.
