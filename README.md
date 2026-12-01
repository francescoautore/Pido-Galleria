# Pido Galleria

App Android che indicizza copie e somiglianze tra foto, audio, documenti e altri file nello spazio condiviso del dispositivo. Richiede **Android 11 (API 30) o successivo**.

## Funzioni

- Scansione locale dello spazio condiviso accessibile, inclusi archivi interni e volumi rimovibili disponibili; file e impronte non vengono caricati su server.
- Barra di avanzamento con percentuale e contatore dei file esaminati. Il denominatore è il numero di file accessibili rilevati; durante la preparazione dell’elenco la barra è indeterminata.
- Copie identiche di qualsiasi tipo tramite SHA-256; foto visivamente simili tramite hash percettivo.
- Audio probabilmente simili tramite titolo, durata e nome. La somiglianza audio è euristica e non equivale a riconoscimento musicale.
- Documenti e altri file duplicati o con nome molto simile. Il confronto dei nomi è limitato ai file della stessa cartella e serve solo a suggerire elementi da rivedere.
- I gruppi basati soltanto su nomi simili partono con **Mantieni** selezionato per tutti gli elementi, per evitare di preselezionare l’eliminazione di documenti diversi.
- Scansione manuale e pianificata ogni 12 ore, quando le condizioni del sistema lo consentono; le scansioni lunghe mostrano una notifica Android.
- La cancellazione avviene solo dopo una conferma esplicita nell’app. È possibile contrassegnare singoli elementi da mantenere.
- I risultati sono divisi in **scaglioni da 30 gruppi**: ogni scaglione ha il proprio pulsante di eliminazione, così non serve cancellare tutto in una volta.
- Nelle **foto visivamente simili** l’app tiene una foto per gruppo e spunta le altre per l’eliminazione, secondo il criterio scelto: **definizione migliore** (risoluzione, poi nitidezza) oppure **più persone che sorridono guardando la fotocamera** (rilevamento volti ML Kit, eseguito sul telefono; a parità vale la definizione). L’analisi riguarda solo le foto nei gruppi simili, parte dallo scaglione aperto e viene ricordata.
- Toccando una foto o un video si apre il **visore a schermo intero**: zoom con due dita o doppio tocco, scorrimento tra gli elementi del gruppo, riproduzione dei video e scelta Mantieni/Elimina direttamente dal visore.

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
