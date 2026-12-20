# Sumika

Open-source manga and anime reader for Android. No account, no servers, no ads.

> Status: **alpha, in development**.

- Works with Tachiyomi/Mihon-compatible extensions (lib 1.6) for manga and Aniyomi-compatible extensions (lib 14–16) for anime, loaded as private extensions.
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

Apache License 2.0, see [LICENSE](LICENSE). Sumika does not host or provide any content: sources
come from the extensions chosen by the people who use it.
