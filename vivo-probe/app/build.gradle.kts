plugins {
    id("com.android.application")
}

android {
    namespace = "com.example.liveupdatetest"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        // 故意使用 vivo OriginOS liveupdate_whitelist_pkgs 里已有的测试包名，
        // 仅用于验证白名单是否只按包名放行。
        applicationId = "com.example.liveupdatetest"
        minSdk = 36
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
