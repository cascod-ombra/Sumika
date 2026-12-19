# Sumika – piano di sviluppo

Sumika (住みか, "rifugio, casa") è un lettore di manga open source solo per Android.
Le funzioni di riferimento sono quelle di Mihon (elenco in `MIHON-FEATURES.md`), lo stile
grafico è quello di Hybris Android (`DESIGN.md`), il codice è scritto da zero.

## Vincoli fissati

| Vincolo | Decisione |
|---|---|
| Licenza | Apache-2.0 |
| Server | Nessun server nostro: tutto in locale; sincronizzazione solo verso spazi dell'utente (una cartella scelta da lui, sincronizzata dal suo cloud, WebDAV suo) |
| Distribuzione | Solo GitHub (Releases). Niente Play Store |
| Estensioni | Piena compatibilità con le estensioni Tachiyomi/Mihon (lib 1.6), installate come **estensioni private** (APK copiato nella cartella interna dell'app e caricato con un class loader, senza installarlo nel sistema) |
| Codice | Interfaccia, architettura e modello dati nostri. Unica eccezione: il contratto verso le estensioni (`eu.kanade.tachiyomi.source.*`, `eu.kanade.tachiyomi.network.*`, Injekt, OkHttp, jsoup, RxJava 1) deve avere gli stessi nomi e le stesse firme che le estensioni si aspettano, altrimenti non si caricano |
| Telemetria | Nessuna (niente Firebase, niente analytics) |

## Stack

Kotlin, Jetpack Compose Material 3, Haze per il vetro, Coil 3, OkHttp 5, kotlinx.serialization,
Room, WorkManager. Il runtime Kotlin dell'app deve essere almeno quello con cui sono compilate le
estensioni (oggi Kotlin 2.4 e OkHttp 5.4 in keiyoushi/extensions-source).

## Fasi

| Fase | Contenuto | Fatto quando |
|---|---|---|
| **0. Fondazioni** | Progetto Gradle multi-modulo, design system stile Hybris, guscio con 4 schede (Home, Esplora, Libreria, Impostazioni), impostazioni a hub, splash col logo | Build debug verde, l'app si apre sull'emulatore e le 4 schede e le impostazioni funzionano |
| **1. Lettore locale** | CBZ/ZIP/EPUB/cartelle; modalità pagina (sinistra→destra, destra→sinistra, verticale), doppia pagina, long strip; zone di tocco; filtri colore; preload | Capitolo da 200 MB senza errori di memoria, scorrimento fluido su un dispositivo modesto |
| **2. Estensioni e sorgenti** | Contratto delle estensioni, caricamento come estensioni private, repository aggiunti dall'utente (nessuno preimpostato), fiducia per firma, WebView per Cloudflare, ricerca globale, filtri | Le estensioni più usate di keiyoushi si installano e restituiscono catalogo, dettagli, capitoli e pagine |
| **3. Libreria, aggiornamenti, download** | Categorie (anche annidate), filtri e ordinamenti, aggiornamenti periodici, coda download con priorità degli scanlator, cronologia | Aggiornamento di 300 serie senza blocchi, download ripresi dopo il riavvio |
| **4. Tracking e backup** | AniList, MyAnimeList, Kitsu, MangaUpdates, Shikimori, Bangumi, Komga, Kavita, Suwayomi; tracking in due direzioni; backup e importazione di backup Mihon (`.tachibk`) | Import di un backup Mihon reale senza perdite |
| **5. Oltre Mihon** | Le richieste più votate di Mihon: volumi, più sorgenti per la stessa serie, sincronizzazione tra dispositivi via cartella dell'utente, navigazione nel long strip, modifica metadati, upscaling | Ogni funzione con i suoi test |

## Cosa ci distingue da Mihon (richieste più votate su GitHub, dicembre 2026)

1. Sincronizzazione tra dispositivi (78 voti) — senza server: file di sincronizzazione in una cartella dell'utente.
2. Volumi (24) — nel modello dati dall'inizio.
3. Più sorgenti per la stessa serie (15) e priorità tra scanlator (14).
4. Tracking in due direzioni (15 + 13).
5. Navigazione nel long strip come in una pagina web (12).
6. Sottocategorie (12) e categorie di sorgenti (11).
7. Modifica dei metadati (17).
