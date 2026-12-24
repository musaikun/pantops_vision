plugins { id("com.android.application") }

android {
    namespace = "app.pantops.vision"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.pantops.vision"
        minSdk = 24
        targetSdk = 36
        versionCode = 14
        versionName = "0.7.4"
        // 実機は arm64。エミュレータで試すときは -Pabi=x86_64
        ndk { abiFilters += providers.gradleProperty("abi").getOrElse("arm64-v8a") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = true }
}

// 配布の自動化（.github/workflows/release.yml）が版を読む
tasks.register("printVersion") {
    val code = android.defaultConfig.versionCode; val name = android.defaultConfig.versionName
    doLast { println("$code\n$name") }
}

dependencies {
    val camera = "1.6.2"
    implementation("androidx.camera:camera-camera2:$camera")
    implementation("androidx.camera:camera-lifecycle:$camera")
    implementation("androidx.camera:camera-view:$camera")
    implementation("androidx.core:core:1.17.0")
    implementation("androidx.activity:activity:1.11.0")
    implementation("com.google.ai.edge.litert:litert:2.5.0")
    // これが無いと GPU が見つからず、黙って CPU で動く
    implementation("com.google.ai.edge.litert:litert-gpu:2.5.0")
    implementation("com.google.ar:core:1.58.0")
    testImplementation("junit:junit:4.13.2")
}
