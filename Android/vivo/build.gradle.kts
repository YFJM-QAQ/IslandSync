plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.yfjm.islandsync.vivo"

    compileSdk {
        version = release(37)
    }

    defaultConfig {
        // vivo Live Updates 白名单条目，仅作为原子岛通信分包。
        applicationId = "com.example.liveupdatetest"
        minSdk = 26
        targetSdk = 37
        // 保持同签名覆盖升级：保留 UID 与已授权限。
        versionCode = 10
        versionName = "1.0.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.02.01"))
    implementation("androidx.activity:activity-compose:1.8.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.core:core-ktx:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.6.1")
    implementation("top.yukonga.miuix.kmp:miuix-android:0.8.8")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
