import java.util.Properties

val fb = Properties().apply { rootProject.file("firebase.properties").takeIf { it.exists() }?.reader(Charsets.UTF_8)?.use { load(it) } }
fun fbq(k: String) = "\"" + (fb.getProperty(k) ?: "") + "\""

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.example.gauges"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.gauges"   // должен совпадать с часами (Data Layer)
        minSdk = 29
        targetSdk = 35
        versionCode = 42
        versionName = "0.42"
        buildConfigField("String", "FB_API_KEY", fbq("apiKey"))
        buildConfigField("String", "FB_APP_ID", fbq("appId"))
        buildConfigField("String", "FB_PROJECT", fbq("projectId"))
        buildConfigField("String", "FB_DB_URL", fbq("dbUrl"))
        buildConfigField("String", "WEB_CLIENT_ID", fbq("webClientId"))   // вход через Google (веб-клиент OAuth проекта)
        buildConfigField("String", "SHEET_ID", fbq("sheetId"))   // Google Таблица Ника «Батареи · аналитика» (0.41)
        buildConfigField("int", "WEAR_CODE", project.property("wearVersionCode") as String)   // версия часов внутри телефона
    }
    signingConfigs {
        getByName("debug") {   // общий ключ для телефона и часов: без него Data Layer не свяжет приложения
            storeFile = rootProject.file("keystore/debug.keystore")
            storePassword = "android"; keyAlias = "androiddebugkey"; keyPassword = "android"
        }
    }
    buildTypes {
        release {   // компактная сборка для обновлений; подпись тем же ключом, что и раньше
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation(project(":shared"))
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-database")
    implementation("com.google.firebase:firebase-auth")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.gms:play-services-auth:21.2.0")   // разрешение на Google Таблицу (0.41)
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.material3:material3")
}

// Приложение часов едет внутри приложения телефона (assets/watch.apk): телефон сам обновляет часы.
val wearAssets = layout.buildDirectory.dir("generated/wearAssets")
val copyWearApk = tasks.register<Copy>("copyWearApk") {
    dependsOn(":wear:assembleRelease")
    from(project(":wear").layout.buildDirectory.file("outputs/apk/release/wear-release.apk"))
    into(wearAssets)
    rename { "watch.apk" }
}
android.sourceSets["main"].assets.srcDir(wearAssets)
tasks.named("preBuild") { dependsOn(copyWearApk) }
