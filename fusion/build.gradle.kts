plugins { alias(libs.plugins.android.application) }
android {
    namespace = "com.example.islandfusion"
    compileSdk { version = release(36) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "com.example.islandfusion.windowcheck"
        minSdk = 31
        targetSdk = 36
        versionCode = 12
        versionName = "0.7.1-window"
    }
    buildFeatures { aidl = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildTypes { release { isMinifyEnabled = false } }
}
dependencies {
    implementation(project(":island-super-island"))
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
