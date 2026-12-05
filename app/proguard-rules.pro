# Regole R8 per la versione release di Pido Galleria.
# Room, WorkManager, ML Kit, Coil e Compose portano già le proprie regole: qui solo ciò che
# l'app usa per nome.

# Il risultato del confronto salvato su file contiene il nome del tipo di gruppo (valueOf).
-keep enum it.pidogalleria.app.GroupType { *; }

# Worker creati da WorkManager per nome di classe.
-keep class it.pidogalleria.app.ScanWorker { <init>(...); }
-keep class it.pidogalleria.app.GroupsWorker { <init>(...); }
-keep class it.pidogalleria.app.SensitiveWorker { <init>(...); }
-keep class it.pidogalleria.app.ChildVoiceWorker { <init>(...); }
-keep class it.pidogalleria.app.JunkWorker { <init>(...); }

# TensorFlow Lite (Play Services) usa JNI.
-keep class org.tensorflow.lite.** { *; }
-dontwarn org.tensorflow.lite.**
-keep enum it.pidogalleria.app.SensitiveDetector$Category { *; }

# Stack trace leggibili in caso di errore.
-keepattributes SourceFile,LineNumberTable
