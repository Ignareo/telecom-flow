import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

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
        versionCode = 5
        versionName = "1.2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        resourceConfigurations += listOf("zh")
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    /**
     * 自用侧载签名：默认复用 `~/.android/debug.keystore`（`CN=Android Debug`）。
     *
     * 为什么用 debug 证书：设备上已装的包就是同一张证书
     * （SHA-256 `79e2c999…1c84`），`adb install -r` 才能原地升级、保住 datastore 里的真实凭据与历史。
     * 换独立发布证书会让已装包与新包签名不一致，必须先卸载（等于清数据）——那是另一条路径。
     * 需要正式证书时在 `android/keystore.properties`（已 gitignore）放四项即可覆盖，无需改代码。
     */
    signingConfigs {
        create("release") {
            val propsFile = rootProject.file("keystore.properties")
            if (propsFile.exists()) {
                val props = Properties().apply { propsFile.inputStream().use { load(it) } }
                storeFile = rootProject.file(props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            } else {
                storeFile = File(System.getProperty("user.home"), ".android/debug.keystore")
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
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
            signingConfig = signingConfigs.getByName("release")  // 不再产出 unsigned 包
        }
        create("releaseLike") {
            initWith(getByName("release"))                      // 与 release 同 minify/shrink/RAW_CACHE_ENABLED=false
            isDebuggable = true                                 // 唯一差异：可 run-as 取证（N6）
            signingConfig = signingConfigs.getByName("debug")   // M1–M2 免 release keystore 直接装
        }
    }

    // 产物命名：TelecomFlow-v<versionName>-<buildType>.apk（如 TelecomFlow-v1.0.0-release.apk），
    // 取代 AGP 默认的 app-release.apk；check_size.sh 的 DEFAULT_APK 与此同步。
    androidComponents {
        onVariants { variant ->
            val vName = variant.outputs.single().versionName.get()
            variant.outputs.single().outputFileName.set("TelecomFlow-v$vName-${variant.name}.apk")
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
