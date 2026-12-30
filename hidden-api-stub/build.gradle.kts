plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.mooddsu.hiddenapistub"
    compileSdk = 35

    defaultConfig {
        minSdk = 29
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
