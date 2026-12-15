// AGP 9.0–9.5 の組み込み Kotlin は、指定が無いと Kotlin 2.2.10 を使う。
// 最新の安定版（2.5.0）に揃えるため、ここで版を固定する。
// ミラー環境（AMATEUR_LOCAL_MIRROR=1）でも同じ解決順にする。
buildscript {
    repositories {
        if (System.getenv("AMATEUR_LOCAL_MIRROR") == "1") {
            maven { url = uri("http://127.0.0.1:18080/google"); isAllowInsecureProtocol = true }
            maven { url = uri("http://127.0.0.1:18080/central"); isAllowInsecureProtocol = true }
        } else {
            google()
            mavenCentral()
        }
    }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
    }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
}
