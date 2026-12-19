# Sumika – linguaggio grafico

Sumika riprende il linguaggio grafico di Hybris Android (struttura Material 3 Expressive, carattere
a metà tra Spotify e Apple Music). Il codice è riscritto: Hybris è GPL-3.0, Sumika Apache-2.0.

## Struttura

- **Quattro schede** in una barra a vetro flottante (pillola, sfocatura dietro, bordo chiaro
  sottile). Icona a contorno, piena quando la scheda è aperta; pillola scura dietro quella aperta;
  piccolo rimpicciolimento al tocco.
  - **Home** – continua a leggere, ultimi aggiornamenti della libreria, scorciatoie.
  - **Esplora** – sorgenti, ricerca globale, estensioni.
  - **Libreria** – le tue serie, filtri a pillola, categorie, download, cronologia.
  - **Impostazioni** – elenco a hub.
- **Intestazione delle schede**: titolo grande a sinistra (26 sp, ExtraBold, spaziatura -0,5),
  azioni e logo in alto a destra. In Home il logo sta a sinistra e al centro ci sono i filtri.
- **Impostazioni a hub**: scheda dell'app in cima (logo, nome, versione, tema), poi gruppi con
  titolo in grassetto; ogni riga ha icona a contorno bianca, titolo, sottotitolo grigio e freccia, e
  apre la sua pagina. Una categoria può contenere altre pagine. Indietro torna alla categoria.
- **Pagine interne**: freccia indietro e titolo; sezioni con titolo e spiegazione breve in grigio.
- **Finestre e pannelli a vetro**: fondo scuro semitrasparente, sfocatura del sistema dietro
  (Android 12+), quasi pieno dove la sfocatura non c'è.
- **Splash**: il logo per circa un secondo all'apertura (ingrandimento leggero, poi dissolvenza),
  solo a un vero avvio.

## Colori

- Fondo nero pieno `#000000` (OLED); superfici `#0D0D0D`, `#161616`, `#242424` con un filo del
  colore del tema (2–5 %); testo secondario `#B3B3B3`; bordi `#3E3E3E`.
- Ogni tema nasce da un solo colore: accento pieno solo su elementi piccoli (pulsanti, icone
  attive, barre), versione chiara e scura derivate.
- Tema **Adattivo** (predefinito): l'accento segue la copertina della serie che stai leggendo, con
  un passaggio morbido (1,2 s). Senza copertina: Cremisi `#EE2A4A`.
- Altri temi: Verde `#1DB954`, Smeraldo `#10B981`, Indaco `#6366F1`, Ciano `#06B6D4`,
  Ambra `#F59E0B`, Corallo `#FF7A59`, Lavanda `#A78BFA`, Cremisi `#EE2A4A`.

## Forme e testo

- Angoli: 12, 14, 18, 24, 28 dp (dal più piccolo al più grande); copertine 12 dp; pillole 50 %.
- Titolo di sezione 22 sp ExtraBold; righe 16 sp Medium con sottotitolo 13 sp; filtri 13 sp SemiBold.
- Font Roboto di sistema.
