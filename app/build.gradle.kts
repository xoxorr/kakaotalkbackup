import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

fun propOrEnv(key: String, default: String = ""): String {
    return (project.findProperty(key) as String?)
        ?: localProps.getProperty(key)
        ?: System.getenv(key)
        ?: default
}

val configuredAppId = propOrEnv("APP_APPLICATION_ID", "com.kakaomediabackup")
val googleWebClientId = propOrEnv("GOOGLE_WEB_CLIENT_ID", "")
val releaseStoreFile = propOrEnv("RELEASE_STORE_FILE", "")
val releaseStorePassword = propOrEnv("RELEASE_STORE_PASSWORD", "")
val releaseKeyAlias = propOrEnv("RELEASE_KEY_ALIAS", "")
val releaseKeyPassword = propOrEnv("RELEASE_KEY_PASSWORD", "")

android {
    namespace = "com.kakaomediabackup"
    compileSdk = 36

    defaultConfig {
        applicationId = configuredAppId
        minSdk = 30 // Android 11+
        targetSdk = 36 // 최신 안정 버전
        versionCode = 5
        versionName = "1.2.0-drawer-fast"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }

        // 비밀 키를 하드코딩하지 않으며, 선택적 Web Client ID만 빌드 설정으로 주입 (공개 식별자, 비어 있어도 Android OAuth SHA-1 인증 동작)
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"$googleWebClientId\"")
        buildConfigField("String", "PHOTOS_APPEND_SCOPE", "\"https://www.googleapis.com/auth/photoslibrary.appendonly\"")
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("safeShare") {
            dimension = "distribution"
            // 한국 Google Play 프로텍트 보이스피싱 방지 정책(사이드로딩 시 BIND_ACCESSIBILITY_SERVICE 자동 차단)을
            // 정식 준수하여 민감 권한 없이 공유 시트 및 시스템 멀티 포토피커로 즉시 설치·사용 가능한 에디션
            buildConfigField("Boolean", "ENABLE_ACCESSIBILITY_AUTOMATION", "false")
        }
        create("fullAutomation") {
            dimension = "distribution"
            // Google Play Console 내부 테스트 등 공식 스토어 경로 설치용 접근성 자동화 포함 에디션
            buildConfigField("Boolean", "ENABLE_ACCESSIBILITY_AUTOMATION", "true")
        }
    }

    signingConfigs {
        if (releaseStoreFile.isNotBlank() && rootProject.file(releaseStoreFile).exists()) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfigs.findByName("release")?.let {
                signingConfig = it
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.incremental", "true")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.exifinterface)

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.okhttp)

    implementation(libs.play.services.auth)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.room.testing)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
}
