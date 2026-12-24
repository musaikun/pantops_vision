plugins {
    id("com.android.application") version "9.5.3" apply false
    // AGP に付いてくる Kotlin では LiteRT 2.5 を読めないので、版だけ上げる（モジュールには適用しない）
    id("org.jetbrains.kotlin.android") version "2.5.0" apply false
}
