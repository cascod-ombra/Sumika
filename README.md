# Sumika

Open-source manga and anime reader for **Android** and **Windows**. No account, no servers, no ads.

> Status: **alpha, in development**.

## Download

| | Releases | How to install |
| --- | --- | --- |
| **Android** (8.0 or newer) | [Android releases](https://github.com/cascod-ombra/Sumika/releases?q=%22%28Android%29%22&expanded=true) | Download the `.apk` and install it |
| **Windows** (10 or 11, x64) | [Windows releases](https://github.com/cascod-ombra/Sumika/releases?q=%22%28Windows%29%22&expanded=true) | Run the file ending in `-setup.exe`. Sumika opens after installation. |

The Windows EXE is not code-signed, so Windows SmartScreen may warn you the first time.
The two apps have their own version numbers.

## What it does

- Works with Tachiyomi/Mihon-compatible extensions (lib 1.6) for manga and Aniyomi-compatible extensions (lib 14–16) for anime, loaded as private extensions.
- Plays episodes on TVs that support DLNA (most Samsung, LG and Sony), over the home Wi-Fi, with no extra app or account.
- Automatic downloads for the series you choose, and a calendar of the next anime episodes in your library (Android).
- Optional progress both ways with AniList and MyAnimeList.
- Previous, next and pause from the system media controls (Android).
- Optional sharper picture for low resolution episodes, drawn by the GPU. Off by default.
- No sources included: you add the extension repositories you trust.
- Everything stays on the device; sync only uses places you own (a folder, your own cloud).
- Distributed only through GitHub Releases.

## Repository layout

| Folder | Contents |
| --- | --- |
| `app/`, `core/`, `source-api/`, `baselineprofile/`, `samples/` | Android app: Gradle project (Kotlin, Jetpack Compose) |
| [`desktop/`](desktop) | Windows app: Rust and Slint, with a small Java process that runs the extensions |
| [`docs/`](docs) | Documents about both |

## Documents

- [Extensions and repositories](docs/EXTENSIONS.md)
- [Roadmap](docs/ROADMAP.md)
- [Work plan](docs/WORKPLAN.md)
- [Design language](docs/DESIGN.md)
- [Reference features](docs/MIHON-FEATURES.md)

## Building

**Android**: you need JDK 17 and the Android SDK.

```
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

**Windows**: see [desktop/README.md](desktop/README.md#building).

## License

Apache License 2.0, see [LICENSE](LICENSE).

## Disclaimer

Sumika does not host, provide or distribute any content. It ships with no sources: any content
comes from third-party extensions and repositories that users add themselves. The developer is not
affiliated with those extensions, repositories or websites and is not responsible for them or for
what they serve. Use only sources you trust and are allowed to use where you live.
