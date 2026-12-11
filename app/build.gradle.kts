plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val signingStorePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
val signingKeyAlias = System.getenv("ANDROID_KEY_ALIAS")
val signingKeyPassword = System.getenv("ANDROID_KEY_PASSWORD")
val signingKeystore = file("release-key.jks")

android {
    namespace = "com.mijornalcontrol.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.mijornalcontrol.app"
        minSdk = 23
        targetSdk = 35
        versionCode = 11
        versionName = "1.10"
    }

    signingConfigs {
        create("release") {
            if (!signingKeystore.exists() ||
                signingStorePassword.isNullOrBlank() ||
                signingKeyAlias.isNullOrBlank() ||
                signingKeyPassword.isNullOrBlank()
            ) {
                throw GradleException(
                    "Falta la clave permanente o alguno de los secretos de firma de GitHub."
                )
            }
            storeFile = signingKeystore
            storeType = "PKCS12"
            storePassword = signingStorePassword
            keyAlias = signingKeyAlias
            keyPassword = signingKeyPassword
        }
    }

    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
