# Pido Galleria

App Android che indicizza copie e somiglianze tra foto, audio, documenti e altri file nello spazio condiviso del dispositivo. Richiede **Android 11 (API 30) o successivo**.

## Funzioni

- Scansione locale dello spazio condiviso accessibile, inclusi archivi interni e volumi rimovibili disponibili; file e impronte non vengono caricati su server.
- Barra di avanzamento con percentuale e contatore dei file esaminati. Il denominatore è il numero di file accessibili rilevati; durante la preparazione dell’elenco la barra è indeterminata.
- Copie identiche di qualsiasi tipo (foto, video, audio, documenti, HTML, archivi, APK…) tramite SHA-256, in **ordine cronologico con la più recente in alto**; accanto a ogni file compare la data di modifica. Foto visivamente simili tramite hash percettivo.
- Audio probabilmente simili tramite titolo, durata e nome. La somiglianza audio è euristica e non equivale a riconoscimento musicale.
- Documenti e altri file duplicati o con nome molto simile. Il confronto dei nomi è limitato ai file della stessa cartella e serve solo a suggerire elementi da rivedere.
- La **spunta rossa** indica i file da eliminare. I gruppi basati soltanto su nomi simili partono senza spunte, per evitare di preselezionare l’eliminazione di documenti diversi.
- Tra un gruppo e l’altro c’è più spazio e ogni gruppo ha il pulsante rosso **“Conferma eliminazione dei file spuntati”**, che elimina solo i file spuntati di quel gruppo.
- Scansione manuale e pianificata ogni 12 ore, quando le condizioni del sistema lo consentono; le scansioni lunghe mostrano una notifica Android.
- La cancellazione avviene solo dopo una conferma esplicita nell’app. È possibile contrassegnare singoli elementi da mantenere.
- I risultati sono divisi in **scaglioni da 50 gruppi**, uno sotto l’altro nella stessa pagina: si scorre verso il basso e il pulsante in fondo elimina i file spuntati dello scaglione visibile sullo schermo, così non serve cancellare tutto in una volta.
- Gli scaglioni sono **stabili**: dopo un’eliminazione i file dello scaglione successivo restano nel loro scaglione e non scalano in quello appena verificato. In basso c’è anche il pulsante per eliminare **tutti i file spuntati della categoria** scelta (Foto, Video, Audio, …).
- Negli **audio** tenuti c’è una seconda spunta, facoltativa, per spostarli nella cartella **Musica/“Audio salvati”** con il pulsante in basso.
- Sezione **Audio con bambini**: gli audio vengono ascoltati sul telefono, senza internet, con YAMNet (riconoscimento dei suoni di Google, motore TensorFlow Lite da Google Play Services). Quelli con parlato o canto di bambini, balbettio, pianto o risate di neonato e bambini che giocano sono elencati dal più sicuro e segnati con “👶 Voci di bambini” anche nei gruppi di duplicati. Il modello viene scaricato durante la build.
- Sezione **Audio di WhatsApp**: vocali e audio di WhatsApp (anche Business) in cui non ci sono voci di bambini, dal più recente.
- In entrambe le sezioni gli audio sono a **scaglioni da 50** uno sotto l’altro e ognuno ha la spunta facoltativa per spostarlo in **Musica/“Audio salvati”** (con “Spunta tutte” per scaglione).
- I file delle **app di note** (Samsung Notes, Google Keep, ColorNote, OneNote, Evernote, …) hanno una categoria **Note** a parte e non si mescolano con gli altri.
- La **memoria liberata** si vede in tempo reale durante l’eliminazione, insieme al totale liberato con l’app e allo spazio libero del telefono.
- Sezione **Sensibili**: foto, screenshot e immagini delle note vengono lette sul telefono (riconoscimento del testo di Google ML Kit, scaricato da Google Play Services). Le immagini con **password, dati di account, documenti d’identità, carte o IBAN** vengono spostate nell’album **“Controllare”** della galleria. Gli accessi letti (servizio, utente, password) si vedono nella sezione e con **“Crea nota”** si apre l’app di note scelta con tutti gli account già scritti. “Non è sensibile” rimette l’immagine dov’era. L’analisi prosegue in background e avvisa con una notifica.
- Sezione **Non foto**: meme, buongiornissimi, GIF, disegni e grafiche, immagini sfocate o tutte nere, prodotti, oggetti e panorami senza persone (riconoscimento di volti, etichette e testo di Google ML Kit, sul telefono). Griglia a scaglioni da 50, già spuntata per l’eliminazione (tranne oggetti e panorami fotografati con la fotocamera), con filtro per motivo.
- Sezione **Video social**: video non girati con la fotocamera con scritte o loghi sovrimpressi o musica in sottofondo (YAMNet). Griglia a scaglioni da 50, già spuntata.
- Mentre un audio è **in ascolto** compare una barra in alto (pausa, chiudi): tenendola premuta **3 secondi** si **rinomina** l’audio. “Rinomina” c’è anche nel menu del tocco lungo.
- Gli audio in “Audio salvati” non vengono controllati per le voci di bambini.
- In ogni anteprima ci sono **WhatsApp** (invio diretto) e **Condividi**.
- **Tocco lungo** su un’immagine, un video, un audio o un file: menu per **condividerlo** (WhatsApp, Instagram, Telegram…), aprirlo o eliminarlo.
- Si può **eliminare in tutte le categorie**: anche in Sensibili, Audio di WhatsApp e Audio con bambini c’è una spunta “Elimina” per ogni elemento (con “Spunta tutte” per categoria o scaglione) e il pulsante in basso.
- Dopo un’azione con i pulsanti in basso su uno scaglione (elimina, sposta in galleria), lo schermo scorre da solo all’inizio dello **scaglione successivo**.
- **Ferma** interrompe la scansione e tutte le analisi in background (riprendono con la prossima scansione); **Ricomincia da capo** cancella i risultati calcolati e rifà una scansione completa, senza toccare i file.
- Lo **scaglione attivo** (il primo visibile sullo schermo, su cui agiscono i pulsanti in basso) è evidenziato in verde; gli altri sono attenuati.
- **Doppioni** (copie identiche) e **Simili** (foto, video e audio simili, nomi simili) sono categorie separate.
- Il **confronto dei file** (ricerca dei duplicati) avviene in background e prosegue anche ad app chiusa; al termine arriva una notifica. Il risultato viene salvato e riaperto subito agli avvii successivi; eliminazioni e spostamenti fatti dall’app lo aggiornano senza rifare il confronto.
- Nelle **foto visivamente simili** resta senza spunta solo la foto migliore; tutte le altre sono spuntate per l’eliminazione. Criteri in ordine: **più persone che guardano la fotocamera** (occhi aperti, viso rivolto all’obiettivo), poi più sorrisi, poi definizione (risoluzione e nitidezza). Il rilevamento volti usa ML Kit ed è eseguito sul telefono; l’analisi riguarda solo le foto nei gruppi simili, parte dallo scaglione aperto e viene ricordata.
- **Video simili**: durata quasi uguale e fotogrammi al 25%, 50% e 75% visivamente uguali; si tiene quello a risoluzione più alta.
- **Video scaricati dai social** (TikTok, Instagram, Facebook, Snapchat, X, app di download da YouTube) sono riconosciuti da cartella e nome del file e risultano **spuntati per l’eliminazione** per impostazione predefinita. WhatsApp e Telegram sono esclusi perché contengono soprattutto video personali.
- **Foto e video non visibili in galleria** (cartelle nascoste o con `.nomedia`, escluse miniature, cache, cestino e immagini sotto 30 KB) si rivedono in una **griglia**, a scaglioni da 50 uno sotto l’altro, e sono **già spuntati per l’eliminazione**: un tocco toglie la spunta di eliminazione e mette quella di spostamento nell’album **“Foto e video salvati”** (cartella Immagini), un altro tocco la rimette da eliminare; un doppio tocco lascia il file dov’è, senza eliminarlo; tenendo premuto si apre a schermo intero. I pulsanti in basso eliminano o spostano i file dello scaglione visibile.
- **Screenshot** in una categoria a parte, divisi in scaglioni da 50 (dal più recente) e **già spuntati per l’eliminazione**, tranne quelli modificati: versione quasi identica a uno screenshot più vecchio (la copia con frecce o scritte), nome con segni di modifica (edit, markup, _1, (1)…) o metadati di un editor di foto. In caso di dubbio lo screenshot è tenuto.
- Accanto a ogni file compare la **fonte**: WhatsApp, Telegram, un social (TikTok, Instagram, …), Fotocamera, Screenshot, Download, Galleria, Fuori galleria oppure Altro con il nome della cartella. È dedotta dal percorso del file.
- Il confronto per nomi simili vale solo per documenti, audio e altri file: per foto e video conta il contenuto visivo.
- Toccando una foto o un video si apre il **visore a schermo intero**: zoom con due dita o doppio tocco, scorrimento tra gli elementi del gruppo, riproduzione dei video e spunta rossa di eliminazione direttamente dal visore.

## Accesso ai file

Per esaminare documenti e file non multimediali Android richiede il permesso speciale **Consenti accesso a tutti i file**. Quando avvii una scansione, l’app spiega il motivo e apre la relativa schermata Impostazioni; tornando all’app con il permesso concesso, la scansione parte automaticamente.

L’accesso riguarda i file nello spazio condiviso. Android continua a proteggere le cartelle private delle altre app, per esempio `Android/data`. Google Play limita l’uso di `MANAGE_EXTERNAL_STORAGE`; questo progetto genera un APK installabile manualmente e non una build pronta per la pubblicazione sul Play Store.

## Build dell’APK

Ogni push su `main` avvia il workflow **Android APK**. Al termine, l’APK debug installabile è disponibile nell’artefatto GitHub Actions `Pido-Galleria-debug-apk`. Le chiavi debug generate nelle build automatiche possono cambiare tra una run e l’altra: per passare a un APK di una nuova run potrebbe essere necessario disinstallare la versione precedente, perdendo il catalogo locale dell’app.

Per build locale, con Android SDK 35, JDK 17 e Gradle 8.9:

```sh
gradle assembleDebug
```

L’APK viene creato in `app/build/outputs/apk/debug/app-debug.apk`.
