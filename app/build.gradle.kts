import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
val firebaseFile = rootProject.file("firebase.properties")
val fb = Properties().apply {
    if (firebaseFile.isFile) firebaseFile.reader(Charsets.UTF_8).use { load(it) }
}
fun fbq(key: String): String {
    val value = fb.getProperty(key, "").trim()
    return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + "\""
}
if (firebaseFile.isFile) {
    require(listOf("apiKey", "appId", "projectId", "dbUrl", "webClientId").all {
        !fb.getProperty(it).isNullOrBlank()
    }) { "firebase.properties: заполните обязательные поля из firebase.properties.example" }
}

android {
    namespace = "com.example.gauges"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.gauges"   // должен совпадать с часами (Data Layer)
        minSdk = 29
        targetSdk = 35
        versionCode = 57
        versionName = "0.57"
        buildConfigField("String", "FB_API_KEY", fbq("apiKey"))
        buildConfigField("String", "FB_APP_ID", fbq("appId"))
        buildConfigField("String", "FB_PROJECT", fbq("projectId"))
        buildConfigField("String", "FB_DB_URL", fbq("dbUrl"))
        buildConfigField("String", "WEB_CLIENT_ID", fbq("webClientId"))   // вход через Google (веб-клиент OAuth проекта)
        buildConfigField("String", "SHEET_ID", fbq("sheetId"))   // Google Таблица Ника «Батареи · аналитика» (0.41)
        buildConfigField("int", "WEAR_CODE", project.property("wearVersionCode") as String)   // версия часов внутри телефона
        testInstrumentationRunner = "com.example.gauges.FamilyAndroidJUnitRunner"
        // CI Auth+RTDB emulator seed (seed_auth_rtdb_emulator.mjs → GITHUB_ENV EMU_*)
        mapOf(
            "uidA" to "EMU_UID_A",
            "emailA" to "EMU_EMAIL_A",
            "passA" to "EMU_PASS_A",
            "uidB" to "EMU_UID_B",
            "emailB" to "EMU_EMAIL_B",
            "passB" to "EMU_PASS_B",
        ).forEach { (arg, env) ->
            providers.environmentVariable(env).orNull?.let {
                testInstrumentationRunnerArguments[arg] = it
            }
        }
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
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // Robolectric SDK jars: same Google Maven Central mirror as settings.gradle.kts
            it.systemProperty(
                "robolectric.dependency.repo.url",
                "https://maven-central.storage-download.googleapis.com/maven2/",
            )
            it.systemProperty("robolectric.dependency.repo.id", "google-maven-central")
        }
    }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.13")
    testImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test:core:1.6.1")
    // coroutines come via :shared / app; no extra androidTest dep (avoids cold Maven 429)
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
val rotatedWear = providers.environmentVariable("BATAREI_ROTATED_WEAR_APK").orNull?.let { file(it) }
val copyWearApk = tasks.register<Sync>("copyWearApk") {
    if (rotatedWear != null) {
        require(rotatedWear.isFile) { "BATAREI_ROTATED_WEAR_APK: файл не найден" }
        from(rotatedWear)
    } else {
        dependsOn(":wear:assembleRelease")
        from(project(":wear").layout.buildDirectory.file("outputs/apk/release/wear-release.apk"))
    }
    into(wearAssets)
    rename { "watch.apk" }
}
android.sourceSets["main"].assets.srcDir(wearAssets)
tasks.named("preBuild") {
    dependsOn(copyWearApk)
    doLast { check(wearAssets.get().file("watch.apk").asFile.isFile) { "Не найден подписанный APK часов" } }
}
