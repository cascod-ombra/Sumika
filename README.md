# Sumika

Open-source manga and anime reader for Android. No account, no servers, no ads.

> Status: **alpha, in development**.

- Works with Tachiyomi/Mihon-compatible extensions (lib 1.6) for manga and Aniyomi-compatible extensions (lib 14–16) for anime, loaded as private extensions.
- Plays episodes on TVs that support DLNA (most Samsung, LG and Sony), over the home Wi-Fi, with no extra app or account.
- Automatic downloads for the series you choose, and a calendar of the next anime episodes in your library.
- Optional progress both ways with AniList and MyAnimeList.
- Previous, next and pause from the system media controls.
- Optional sharper picture for low resolution episodes, drawn by the phone's GPU. Off by default.
- No sources included: you add the extension repositories you trust.
- Everything stays on the device; sync only uses places you own (a folder, your own cloud).
- Distributed only through GitHub Releases.

## Documents

- [Extensions and repositories](docs/EXTENSIONS.md)
- [Roadmap](docs/ROADMAP.md)
- [Work plan](docs/WORKPLAN.md)
- [Design language](docs/DESIGN.md)
- [Reference features](docs/MIHON-FEATURES.md)

## Building

You need JDK 17 and the Android SDK.

```
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

## License

Apache License 2.0, see [LICENSE](LICENSE).

## Disclaimer

Sumika does not host, provide or distribute any content. It ships with no sources: any content
comes from third-party extensions and repositories that users add themselves. The developer is not
affiliated with those extensions, repositories or websites and is not responsible for them or for
what they serve. Use only sources you trust and are allowed to use where you live.
