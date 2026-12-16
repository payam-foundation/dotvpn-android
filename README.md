<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/readme-header-dark.svg">
  <img alt="Dot VPN" src=".github/readme-header-light.svg">
</picture>

# dotvpn-android

[![CI](https://github.com/payam-foundation/dotvpn-android/actions/workflows/ci.yml/badge.svg)](https://github.com/payam-foundation/dotvpn-android/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/payam-foundation/dotvpn-android?include_prereleases)](https://github.com/payam-foundation/dotvpn-android/releases)
[![Status: beta](https://img.shields.io/badge/status-beta-orange)](#status)
[![License: AGPL-3.0](https://img.shields.io/badge/license-AGPL--3.0-blue)](LICENSE)

The Android app of [Dot VPN](https://github.com/payam-foundation/dotvpn-wire#related-repositories). Kotlin and Jetpack Compose, minSdk 26, English and Persian (RTL). The tunnel logic is the same Go client as on desktop, bound with gomobile.

## Status

Beta. A live smoke test on an arm64 API 34 emulator passes (TCP and UDP through the tunnel). Only `arm64-v8a` and `x86_64` are built, so 32-bit ARM phones are not supported.

## Features

- One screen: status, connect, active carrier, server list.
- Invite import by `dv://` link, QR scan or paste.
- Per-app split tunnelling.
- Kill switch through the system's Always-on VPN with "Block connections without VPN".
- **Network test** in Settings: disconnects Dot VPN (refuses while Always-on is live), runs ISP-path probes via `Mobile.runNetcheck`, seals `kind=netcheck`, queues upload or email fallback.
- UDP (QUIC, STUN, other resolvers) rides the tunnel when the node advertises it.
- No analytics. Crash reporting is opt-in only (off by default; Sentry `dv-android`). Go logs warnings only and persists nothing.

## How it works

Android owns the device, routes and DNS; Go only reads and writes packets on the descriptor it is handed. Every socket the engine opens goes through `VpnService.protect` first, otherwise it would loop into the VPN. The connect ladder (direct tier, then reverse/dns) is the same as [dotvpn-client](https://github.com/payam-foundation/dotvpn-client#how-it-connects).

```mermaid
flowchart LR
    ui["Compose UI<br/>status, invite, split tunnel"]
    svc["Foreground VpnService<br/>TUN device, routes, DNS"]
    engine["Go engine, gomobile AAR<br/>dotvpn-client/mobile: gVisor, tiered race"]
    server(["relay or core node"])

    ui -->|"connect, settings"| svc
    svc -->|"TUN fd + protect()"| engine
    engine -->|"protected sockets"| server

    classDef focal fill:#fdf0ea,stroke:#eb6c36,color:#2d3142
    classDef ext fill:#f5f5f5,stroke:#7a8399,stroke-dasharray:4 3,color:#2d3142
    class svc focal
    class server ext
```

```mermaid
sequenceDiagram
    participant UI as Compose UI
    participant Svc as DotvpnService
    participant Go as mobile AAR
    participant Edge as node or relay

    UI->>Svc: connect / settings / split tunnel
    Svc->>Svc: build TUN, routes, DNS
    Svc->>Go: Mobile.start(TUN fd) + Protector
    Go->>Edge: tiered race (direct then reverse/dns)
    Go->>Go: probe /generate_204
    Note over Svc,Go: kill switch = Always-on + block without VPN<br/>Go kill_switch ignored
```

### Invites

Import `dv://` (account) or `dvr://` (relay opt-in) by deep link, QR scan or paste. `ImportInvite` writes YAML into app storage; product APIs (`Account`, `Relays`, `Ads`) match the desktop helper. Confirm-replace prompts when an invite would overwrite an existing account.

### AAR contract

`make aar` binds `../dotvpn-client/mobile` into `app/libs/dotvpn.aar` (arm64 + x86_64, 16 KB pages). This repo does not reimplement the ladder; it shells the shared Go engine.

### What CI and lab cover

Android CI builds the AAR, APK and JVM unit tests (plus optional emulator smoke). **[dotvpn-lab](https://github.com/payam-foundation/dotvpn-lab) does not build or run this app** — it black-boxes core/relay binaries and the client library/CLI. Mechanism proofs stay in lab; phone behaviour is this repo's CI and manual/instrumented runs.

## Install

Download `dotvpn.apk` from the [releases page](https://github.com/payam-foundation/dotvpn-android/releases), [verify it](#verify-a-release), and install it. The licence is OSI-approved, so the app can be distributed through F-Droid as well as a signed APK.

1. Open the app and paste, scan or open an invite from your server operator.
2. Tap Connect and accept the system VPN prompt.
3. For a kill switch: Settings, Always-on VPN, enable it and turn on "Block connections without VPN". The app links there.

## Security model

| Resists | Does not resist |
|---|---|
| Carrier blocking: the Go ladder moves between carriers and reconnects after airplane mode or network switches. | A rooted or compromised device. |
| Leaks while the tunnel is down, if Always-on with "Block connections without VPN" is on. | Leaks if you leave that setting off: Android then falls back to your normal connection. |
| IPv6 leaks: routed into the tunnel and dropped by the user-space stack. | Apps you exclude with split tunnelling. |

The Go `kill_switch` option is ignored on Android. The [lab](https://github.com/payam-foundation/dotvpn-lab#what-a-green-result-means) proves stack mechanisms on core/relay/client binaries; it does not run this APK.

## Verify a release

```sh
cosign verify-blob --bundle checksums.txt.sigstore.json \
  --certificate-identity-regexp 'https://github.com/payam-foundation/dotvpn-android/' \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com checksums.txt
sha256sum -c --ignore-missing checksums.txt
```

Release APKs are signed in CI; the repository holds no keys.

## Upgrade and rollback

Install the new APK over the old one. To roll back, install the previous APK over the new one; settings are additive and stay in app storage.

## Development

Requirements: Go (the version in `../dotvpn-client/go.mod`), JDK 17, Android SDK platform 37 with build-tools, NDK r28 or newer (r27+ with the Makefile linker flags also works), and gomobile:

```sh
go install golang.org/x/mobile/cmd/gomobile@latest && gomobile init
```

Check out `dotvpn-client` and `dotvpn-wire` next to this repository.

```sh
make vet       # Go side only, no SDK needed
make aar       # build app/libs/dotvpn.aar from ../dotvpn-client/mobile
make apk       # debug APK in app/build/outputs/apk/debug/
make test      # JVM unit tests
make release   # signed release APK; reads DOTVPN_KEYSTORE* from the environment
```

Live smoke test against a node. Gradle's `connectedDebugAndroidTest` uninstalls the app afterwards, which drops the VPN appop, so install and instrument by hand:

```sh
./gradlew assembleDebug assembleDebugAndroidTest
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell appops set dot.vpn.payam ACTIVATE_VPN allow
adb shell am instrument -w -e invite 'dv://...' dot.vpn.payam.test/androidx.test.runner.AndroidJUnitRunner
```

It connects, fetches `generate_204` over HTTPS and resolves a name over UDP through the tunnel. The AAR needs `-checklinkname=0` because a transitive dependency links `net.zoneCache`, which Go 1.23+ restricts.

### Play Console / Data Safety

Optional crash reporting (user toggle, off by default) may send stack traces to
Sentry EU (`dv-android`). It does not include account keys, invites, traffic
metadata, or precise location. “Report a problem” creates an encrypted file of
recent scrubbed logs that the user emails to report@dotvpn.org; the app uploads
nothing itself. Declare optional crash logs accordingly in Data Safety.

Read [CONTRIBUTING.md](CONTRIBUTING.md) first. Report vulnerabilities as described in [SECURITY.md](SECURITY.md).

## Related repositories

| Repository | Role |
|---|---|
| [dotvpn-wire](https://github.com/payam-foundation/dotvpn-wire) | Shared wire protocol |
| [dotvpn-core](https://github.com/payam-foundation/dotvpn-core) | Server: node, control plane |
| [dotvpn-relay](https://github.com/payam-foundation/dotvpn-relay) | In-country stealth hop |
| [dotvpn-client](https://github.com/payam-foundation/dotvpn-client) | Client library, `dotvpn` CLI, gomobile surface |
| [dotvpn-lab](https://github.com/payam-foundation/dotvpn-lab) | Censorship lab and black-box tests |

## License

[GNU AGPL-3.0-only](LICENSE).
