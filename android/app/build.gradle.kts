import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.keke.telecomflow"
    compileSdk = 37
    compileSdkMinor = 2   // 被测依赖（compose 1.13 / lifecycle 2.11 / core-ktx 1.19）要求 minCompileSdk 37.1+

    defaultConfig {
        applicationId = "com.keke.telecomflow"
        minSdk = 36
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        resourceConfigurations += listOf("zh")
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "RAW_CACHE_ENABLED", "true")
            buildConfigField("boolean", "DEBUG_TOOLS_ENABLED", "true")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            buildConfigField("boolean", "RAW_CACHE_ENABLED", "false")
            buildConfigField("boolean", "DEBUG_TOOLS_ENABLED", "false")
        }
        create("releaseLike") {
            initWith(getByName("release"))                      // 与 release 同 minify/shrink/RAW_CACHE_ENABLED=false
            isDebuggable = true                                 // 唯一差异：可 run-as 取证（N6）
            signingConfig = signingConfigs.getByName("debug")   // M1–M2 免 release keystore 直接装
        }
    }

    splits { abi { isEnable = false } }                         // 单 ABI，不做 split

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/DEPENDENCIES",
                "/META-INF/LICENSE*",
                "/META-INF/NOTICE*",
                "/META-INF/*.kotlin_module",
                "/kotlin/**",
            )
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    // D4：真实 fixture 单源——单测直接用仓库根 tools/fixtures/，不再在 src/test/resources 留副本
    sourceSets["test"].resources.srcDir("../../tools/fixtures")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)

    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)

    implementation(libs.glance.appwidget)
    implementation(libs.work.runtime.ktx)
    implementation(libs.datastore.preferences)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)

    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.datastore.preferences.core)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
