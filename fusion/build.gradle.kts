plugins { alias(libs.plugins.android.application) }
android {
    namespace = "com.example.islandfusion"
    compileSdk { version = release(36) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "com.example.islandfusion"
        minSdk = 31
        targetSdk = 36
        versionCode = 10
        versionName = "0.6.2-alpha"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildTypes { release { isMinifyEnabled = false } }
}
dependencies { implementation(project(":island-super-island")) }
