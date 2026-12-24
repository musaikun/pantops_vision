import java.net.URI
import java.security.MessageDigest

plugins { id("com.android.application") }

android {
    namespace = "app.pantops.vision"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.pantops.vision"
        minSdk = 24
        targetSdk = 36
        versionCode = 2
        versionName = "0.2.0"
        // 実機は arm64。エミュレータで試すときは -Pabi=x86_64
        ndk { abiFilters += providers.gradleProperty("abi").getOrElse("arm64-v8a") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    androidResources { noCompress += "tflite" }
}

/** 認識モデル（RF-DETR Nano・Apache 2.0）を取ってくる。大きいのでリポジトリには入れない */
abstract class FetchModel : DefaultTask() {
    @get:Input abstract val baseUrl: Property<String>
    @get:Input abstract val files: MapProperty<String, String>
    @get:OutputDirectory abstract val out: DirectoryProperty

    @TaskAction
    fun fetch() {
        files.get().forEach { (name, sha256) ->
            val bytes = URI("${baseUrl.get()}/$name").toURL().openStream().use { it.readBytes() }
            val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            check(actual == sha256) { "$name の中身が違う: $actual" }
            out.get().file(name).asFile.writeBytes(bytes)
        }
    }
}

val fetchModel = tasks.register<FetchModel>("fetchModel") {
    baseUrl = "https://huggingface.co/litert-community/RF-DETR-Nano-LiteRT/resolve/de052d53117ab26ccae6718713628ab6fe1683c5"
    files = mapOf(
        "rfdetr_graphA_fp16.tflite" to "de71a9c0c3fb2e1c617f3a79b2ce3541ea33b7ceb9bd5e7edd752b067efe33a1",
        "rfdetr_graphB_fp16.tflite" to "ced9a6b29f8196c6d66c9864a11f4fd2d7e23bb5ab2d0d83f49101f85321fc86",
    )
}
androidComponents {
    onVariants { it.sources.assets?.addGeneratedSourceDirectory(fetchModel, FetchModel::out) }
}

dependencies {
    val camera = "1.6.2"
    implementation("androidx.camera:camera-camera2:$camera")
    implementation("androidx.camera:camera-lifecycle:$camera")
    implementation("androidx.camera:camera-view:$camera")
    implementation("androidx.activity:activity:1.11.0")
    implementation("com.google.ai.edge.litert:litert:2.5.0")
    implementation("com.google.ar:core:1.58.0")
    testImplementation("junit:junit:4.13.2")
}
