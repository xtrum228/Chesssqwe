import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Иконка приложения: из текстового файла app/icon.b64 собираем картинку перед сборкой.
run {
    val resDir = file("src/main/res/mipmap-xxxhdpi")
    resDir.mkdirs()
    val iconFile = file("icon.b64")
    val webp = File(resDir, "ic_launcher.webp")
    val png = File(resDir, "ic_launcher.png")
    var done = false
    if (iconFile.exists()) {
        try {
            val bytes = Base64.getMimeDecoder().decode(iconFile.readText().trim())
            if (bytes.size > 100) {
                png.delete()
                webp.writeBytes(bytes)
                done = true
            }
        } catch (e: Exception) {
            done = false
        }
    }
    if (!done) {
        // запасная пустая иконка, чтобы сборка не падала
        webp.delete()
        png.writeBytes(
            Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg=="
            )
        )
    }
}

android {
    namespace = "com.chessoverlay"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.chessoverlay.helper"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "0.4"

        ndk {
            abiFilters.add("arm64-v8a")
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}
