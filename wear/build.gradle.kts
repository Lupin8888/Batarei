plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.example.gauges.wear"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.gauges"   // тот же, что у телефона (Data Layer)
        minSdk = 30
        targetSdk = 34
        versionCode = (project.property("wearVersionCode") as String).toInt()     // gradle.properties — общий с телефоном
        versionName = project.property("wearVersionName") as String
    }
    signingConfigs {
        getByName("debug") {
            providers.environmentVariable("BATAREI_KEYSTORE").orNull?.let {
                storeFile = rootProject.file(it)
                storePassword = providers.environmentVariable("BATAREI_STORE_PASSWORD").get()
                keyAlias = providers.environmentVariable("BATAREI_KEY_ALIAS").get()
                keyPassword = providers.environmentVariable("BATAREI_KEY_PASSWORD").get()
            }
        }
    }
    buildTypes {
        release {   // компактная сборка: едет внутри обновления телефона и передаётся на часы по Bluetooth
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    buildFeatures { compose = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation(project(":shared"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.wear.compose:compose-material:1.4.0")
    implementation("androidx.wear.compose:compose-foundation:1.4.0")
    implementation("androidx.wear.tiles:tiles:1.4.1")
    implementation("androidx.wear.protolayout:protolayout:1.2.1")
    implementation("androidx.wear.protolayout:protolayout-material:1.2.1")
    implementation("androidx.wear.watchface:watchface-complications-data-source-ktx:1.2.1")
    implementation("com.google.guava:guava:33.3.1-android")
}


// Даже debug-сборка телефона включает release APK часов с тем же сертификатом.
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    doFirst {
        val keystore = providers.environmentVariable("BATAREI_KEYSTORE").orNull
        check(keystore != null && rootProject.file(keystore).isFile) {
            "Укажите внешний файл подписи BATAREI_KEYSTORE для телефона и часов."
        }
    }
}
