plugins { id("com.android.application") }

android {
    namespace = "app.pantops.vision"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.pantops.vision"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("com.google.ar:core:1.58.0")
    testImplementation("junit:junit:4.13.2")
}
