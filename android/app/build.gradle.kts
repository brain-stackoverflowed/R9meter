plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.r9meter"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.r9meter"
        minSdk = 29          // FiiO R9: Android 10 이상
        targetSdk = 34
        versionCode = 10
        versionName = "0.6.0"
    }

    // 고정 서명 키: CI 빌드마다 키가 바뀌면 "업데이트"가 안 되고 삭제 후 재설치만 됨.
    // 개인용 디버그 키라 저장소에 둠 (비밀번호도 안드로이드 기본값).
    signingConfigs {
        getByName("debug") {
            storeFile = file("r9meter-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    // 테마 기본값: 저장소 themes/builtin.json을 앱 assets로 (플러그인과 같은 파일)
    sourceSets {
        getByName("main") { assets.srcDirs("../../themes") }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug") // 개인용: 디버그 키로 서명
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
}
