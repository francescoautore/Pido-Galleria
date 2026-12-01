# Pido Galleria

App Android che individua copie e somiglianze tra immagini e audio, permettendo di rivederli prima di liberare spazio. Richiede **Android 11 (API 30) o successivo**.

## Funzioni

- Scansione locale di immagini e audio; i file non vengono caricati su server.
- Riconoscimento di immagini identiche tramite SHA-256 e di immagini visivamente simili tramite hash percettivo.
- Riconoscimento di audio identici tramite SHA-256 e di candidati simili tramite nome e durata. La somiglianza audio è euristica e non equivale a un riconoscimento musicale.
- Scansione manuale e pianificata in background ogni 12 ore, quando le condizioni della batteria lo consentono.
- Interruttore **Mantieni** per escludere ogni elemento dalla selezione di eliminazione; per ogni gruppo viene suggerito di conservare il file più grande.
- La cancellazione viene richiesta soltanto dopo un’azione esplicita e passa dalla schermata di conferma Android.

## Build dell’APK

Ogni push su `main` avvia il workflow **Android APK**. Al termine, l’APK installabile è disponibile negli artefatti della run di GitHub Actions con nome `Pido-Galleria-debug-apk`. È un APK debug firmato con la chiave debug di Android, adatto all’installazione manuale; per pubblicare su Google Play servirà una build release firmata.

Per build locale, con Android SDK 35, JDK 17 e Gradle 8.9:

```sh
gradle assembleDebug
```

L’APK viene creato in `app/build/outputs/apk/debug/app-debug.apk`.

## Permessi e privacy

L’app richiede accesso alle immagini e agli audio per indicizzarli sul dispositivo. Il catalogo e le impronte sono salvati localmente nell’app. Non è dichiarato il permesso Internet e i media non vengono trasferiti fuori dal telefono. La rimozione effettiva passa dal consenso Android; se si concede accesso soltanto a una selezione di foto, la scansione riguarda solo quelle accessibili.
