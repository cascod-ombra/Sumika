# Sumika

Lettore di manga open source per Android. Nessun account, nessun server, nessuna pubblicità.

> Stato: **alpha in sviluppo** (fase 0 del piano): estensioni e catalogo funzionano, il lettore non ancora.

- Compatibile con le estensioni Tachiyomi/Mihon (lib 1.6), caricate come estensioni private.
- Nessuna sorgente inclusa: aggiungi tu i repository di estensioni di cui ti fidi.
- Tutto resta sul telefono; la sincronizzazione userà solo spazi tuoi (una cartella, il tuo cloud).
- Distribuito solo da GitHub Releases.

## Documenti

- [Estensioni e repository](docs/EXTENSIONS.md)
- [Piano di sviluppo](docs/ROADMAP.md)
- [Linguaggio grafico](docs/DESIGN.md)
- [Funzioni di riferimento (da Mihon)](docs/MIHON-FEATURES.md)

## Compilare

Serve il JDK 17 e l'Android SDK.

```
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

## Licenza

Apache License 2.0, vedi [LICENSE](LICENSE). Sumika non ospita né fornisce contenuti: le sorgenti
arrivano dalle estensioni scelte da chi la usa.
