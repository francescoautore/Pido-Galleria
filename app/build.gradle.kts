plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "it.pidogalleria.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "it.pidogalleria.app"
        minSdk = 30
        targetSdk = 35
        versionCode = 11
        versionName = "2.0.0"
    }

    // Firma della versione release: se nei segreti di GitHub c'è una chiave (RELEASE_KEYSTORE_*)
    // si usa quella, così gli aggiornamenti si installano sopra; altrimenti la chiave di debug.
    val releaseKeystore = System.getenv("RELEASE_KEYSTORE_FILE")?.let { file(it) }?.takeIf { it.isFile }
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD") ?: System.getenv("RELEASE_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // Toglie codice, icone e risorse non usati e ottimizza il resto.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (releaseKeystore != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    // Il modello YAMNet (assets/yamnet.tflite) va letto così com'è.
    androidResources { noCompress += "tflite" }

    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-video:2.7.0")
    implementation("com.google.mlkit:face-detection:16.1.7")
    // Lettura del testo per le immagini sensibili: il modello arriva da Google Play Services,
    // così l'app non cresce di peso.
    implementation("com.google.android.gms:play-services-mlkit-text-recognition:19.0.1")
    // Riconoscimento dei suoni (voci di bambini): motore TensorFlow Lite da Google Play Services.
    implementation("com.google.android.gms:play-services-tflite-java:16.4.0")
    // Etichette delle immagini (prodotti, oggetti, panorami) per la categoria "Non foto".
    implementation("com.google.android.gms:play-services-mlkit-image-labeling:16.0.8")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
