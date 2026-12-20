# Estensioni e repository

Sumika non include nessuna sorgente. Per leggere aggiungi un **repository di estensioni**:
un elenco pubblicato da altri sviluppatori, compatibile con Tachiyomi/Mihon (lib 1.6) per i
manga e con Aniyomi (lib 14–16) per gli anime.

## Come si aggiunge

1. Copia il link del repository (di solito finisce con `index.pb` o `index.min.json`).
2. In Sumika apri **Impostazioni › Estensioni › Aggiungi repository** e incollalo. Se il
   repository è di anime e sei in modalità Manga (o viceversa), Sumika lo mette da solo
   nella modalità giusta.
3. Sumika mostra il nome del repository e l'impronta della sua chiave di firma: se corrisponde
   a quella pubblicata dal repository, tocca **Aggiungi**.
4. Installa le estensioni che ti servono dall'elenco. Restano dentro Sumika: in Android non si
   installa nessuna app e non serve il permesso "installa app sconosciute".

## Dove trovo un repository?

### Manga: Keiyoushi

Il repository manga più usato dalla comunità è **Keiyoushi**:

- sito e istruzioni: https://keiyoushi.github.io
- link da incollare: `https://github.com/keiyoushi/extensions/raw/repo/index.pb`
- impronta della chiave di firma (controlla che Sumika mostri la stessa):
  `9A:DD:65:5A:78:E9:6C:4E:C7:A5:3E:F8:9D:CC:B5:57:CB:5D:76:74:89:FA:C5:E7:85:D6:71:A5:A7:5D:4D:A2`

### Anime: Yuzono

Per gli anime consigliamo **Yuzono** (molte sorgenti, anche italiane come AnimeUnity e
AnimeWorld):

- sito e istruzioni: https://yuzono.github.io
- link da incollare: `https://raw.githubusercontent.com/yuzono/anime-repo/repo/index.min.json`
- impronta della chiave di firma (controlla che Sumika mostri la stessa):
  `CB:EC:12:1A:A8:2E:BB:02:AA:A7:38:06:99:2E:03:68:A9:7D:47:B5:45:1E:D6:52:48:16:D0:30:84:C4:59:05`

Keiyoushi e Yuzono sono progetti indipendenti: Sumika non li controlla, non li ospita e non è
responsabile delle loro estensioni né dei siti a cui portano.

## Fiducia e sicurezza

- Aggiungi solo repository di cui ti fidi: un'estensione esegue codice dentro Sumika e vede
  cosa sfogli sul suo sito.
- Aggiungere un repository vuol dire fidarsi della sua chiave: Sumika rifiuta un'estensione
  che dice di venire da lì ma è firmata con un'altra chiave.
- Un aggiornamento non può cambiare chiave né tornare a una versione precedente.
- Puoi anche installare un APK da file: se la chiave è nuova, Sumika ti mostra l'impronta e
  chiede conferma.
- Rispetta le leggi sul diritto d'autore del tuo paese e sostieni gli autori quando puoi.

---

**English summary.** Sumika ships without sources. Add a Tachiyomi/Mihon-compatible extension
repository you trust in *Settings › Extensions › Add repository*. The most used community
repository is Keiyoushi (https://keiyoushi.github.io, link
`https://github.com/keiyoushi/extensions/raw/repo/index.pb`). For anime, Yuzono (https://yuzono.github.io, link
`https://raw.githubusercontent.com/yuzono/anime-repo/repo/index.min.json`). Both are
independent projects: Sumika does not control or host them.
