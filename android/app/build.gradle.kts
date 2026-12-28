plugins { id("com.android.application") }

android {
    namespace = "app.pantops.vision"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.pantops.vision"
        minSdk = 24
        targetSdk = 36
        versionCode = 31
        versionName = "0.14.4"
        // 実機は arm64。エミュレータで試すときは -Pabi=x86_64
        ndk { abiFilters += providers.gradleProperty("abi").getOrElse("arm64-v8a") }
    }
    buildTypes {
        // 配布は開発用でない形で作る。鍵はこれまでと同じ物（変えると、入れてある物に上書きできない）
        release { signingConfig = signingConfigs.getByName("debug") }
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
    // 日本語の文字の読み取り。端末の中で動く
    implementation("com.google.mlkit:text-recognition-japanese:16.0.1")
    // クラウドの AI。利用者が鍵を入れて、送ると決めたときだけ使う
    implementation("com.anthropic:anthropic-java:3.27.0")
    // Android の外で試すときの、同じ名前の部品
    testImplementation("org.json:json:20250517")
    testImplementation("junit:junit:4.13.2")
}
