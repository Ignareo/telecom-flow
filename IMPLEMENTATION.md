# 电信流量助手（Android 原生）—— 施工文档

> 版本 v1.0 · 配套 `PLAN.md` v1.3
> 适用仓库：`telecom-flow`（Android 17 单设备自用；`compileSdk` / `targetSdk` = 37，`minSdk` = 36，`FGS = 0`）
> 本文只回答「怎么落地」；**契约与判据的唯一出处是 `PLAN.md`**，两者冲突以 `PLAN.md` 为准并在交付回执里报偏差。

## 0. 文档定位与阅读顺序

| 文档 | 角色 | 内容边界 |
|---|---|---|
| `PLAN.md` | 契约层（唯一判据出处） | 需求编号、协议实测结论、S1–S17 状态矩阵、N1–N13 负向断言、M0–M7 验收标准、字段语义 |
| `IMPLEMENTATION.md`（本文） | 施工层 | 目录/文件/类职责、可编译代码全文、构建配置全文、测试矩阵（S/N → 测试类方法 → 命令）、取证脚本、里程碑施工清单 |
| `AGENTS.md` | 仓库纪律 | 提交前自检三条 |

本文**不复述** `PLAN.md` 的论证与取舍理由；每个判据只引用节号（§7.2、§15.2 等），需要理解「为什么」时读 `PLAN.md` 对应节。

### 0.1 谁在哪个阶段读哪节

| 阶段 | 必读 | 产出 |
|---|---|---|
| M0（协议 spike + 环境） | §1.1、§1.8、§10 的 M0 行、附录 A | `tools/get_token.py`、`tools/fixtures/`、`ShiftTest`、`TimestampTest`、`tools/pb_state.py` |
| M1（骨架 + 导入 + 单次查询） | §1 全节、§2、§3.1–3.4、§4、§6.1–6.3 | 可安装 debug APK + 首页数字与小程序一致 |
| M2（调度链 + 通知） | §5 全节、§6.5、§9.1 的 S1–S8/S11/S13–S17、N1–N4/N9/N11–N13 | alarm 闭环 + 通知/开关语义 |
| M3（小组件） | §6.6、§9.2 的 `WidgetHotZoneTest` | 2×1 / 4×1 双热区 |
| M4（计算层） | §3.6、§7、§9.1 的 S9/S12/N5/N10 | 日均、预测、趋势提示 |
| M5（负一屏调研） | §6.6、`PLAN.md` §10.2 | 可行性结论 |
| M6/M7（稳定性 + 体积） | §10、§11、附录 B | releaseLike / release 取证与门禁 |

### 0.2 代码块约定

- 所有 Kotlin 代码块是**可直接落盘编译**的完整文件内容，不是片段；文件路径写在代码块上方的标题里。
- 版本号占位符只在 §1.3 出现（8 个），其余代码不含占位符。
- 包名固定 `com.keke.telecomflow`，源码根 `android/app/src/main/java/com/keke/telecomflow/`。
- 时间一律 `java.time`（`Instant` / `LocalDate` / `Duration` / `ZoneId`），不使用 `kotlin.time` 的 Duration 扩展、不对 `Duration` 用 `*` 运算符（用 `multipliedBy`）。

---

## 1. 工程初始化

### 1.1 环境前置（本机实测事实）

工具链唯一入口：`$ANDROID_TOOLCHAIN_HOME`（SDK / JDK / Gradle 缓存 / 工程缓存全在里面）。

| 项 | 本机状态 | 施工动作 |
|---|---|---|
| 架构 / OS | macOS arm64 | — |
| JDK | `jdk/current` 是**软链** → `/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home`（Homebrew OpenJDK 21），由 `env.sh` 钉好 | 不要用系统 JDK 17；每次开 shell 先 `source $ANDROID_TOOLCHAIN_HOME/env.sh` |
| Android SDK 根 | `$ANDROID_TOOLCHAIN_HOME/sdk`（`ANDROID_HOME` / `ANDROID_SDK_ROOT`） | `android/local.properties` 写 `sdk.dir=$ANDROID_TOOLCHAIN_HOME/sdk`（该文件进 `.gitignore`，新机器上重写一次即可） |
| `platforms` | 只有 `android-37.2` 是 `sdk/platforms/` 下的**真实目录**；`android-35 -> ~/Library/Android/sdk/platforms/android-35`、`android-37 -> ~/Library/Android/sdk/platforms/android-37.0`（后者由 M0 用系统 sdkmanager 装 `platforms;android-37.0` 后建软链）、`android-36 -> android-37.2` | 无需再装；`:app` 用 `compileSdk = 37` + `compileSdkMinor = 2` 解析到 android-37.2 |
| `build-tools` | 34.0.0 / 35.0.0 / 36.0.0 / **37.0.0** | 已满足，无需安装 |
| `platform-tools` | 37.0.1（`adb`） | 真机取证用 |
| Gradle | 本机无 `gradle` 命令；wrapper 钉 **9.8.0**，发行版与缓存都在 `$GRADLE_USER_HOME`（toolchain/gradle） | 构建一律走 `$ANDROID_TOOLCHAIN_HOME/gw <工程目录> <task>`，它自己 source `env.sh` 并把 `--project-cache-dir` 落到 `toolchain/project-cache/telecom-flow` |
| 工程缓存 | `toolchain/project-cache/telecom-flow` | 构建产物仍在工程内 `android/app/build/`，只有缓存与依赖落 toolchain |
| Android Studio | 未安装 | 全部用命令行 + `adb`；不用 IDE 向导 |
| Python | 3.9.6 | `tools/*.py` **禁用 3.10+ 语法**（无 `match`、无 `X \| None` 注解、无 `tomllib`） |
| 设备 | vivo `V2609A`（`10AG960U320021M`），Android 17 / SDK 37 / 1260×2750@560 | M0 已实测落盘 `tools/fixtures/device-baseline.txt`；`env.sh` 里的 `ANDROID_SERIAL=ad0bde19` 是旧机，本工程 `adb` 命令一律显式 `-s 10AG960U320021M` |
| Git | 仓库已初始化并落 §1.7 的 `.gitignore` | 提交前按 `AGENTS.md` 三条自检 |

### 1.2 仓库与模块结构

Gradle 工程根在 `android/`（与 `PLAN.md` §16.1 一致），单模块 `:app`；仓库根的 `tools/` 放电脑端脚本与 fixtures。

```
telecom-flow/
├── PLAN.md                       # 契约（只读，不修改）
├── IMPLEMENTATION.md             # 本文
├── AGENTS.md
├── .gitignore                    # §1.7
├── tools/
│   ├── get_token.py              # 电脑端登录 → token_v2.json + 终端打印同一份 JSON
│   ├── pb_state.py               # DataStore preferences_pb → JSON（附录 A）
│   ├── fixtures/
│   │   ├── qryImportantData.sample.json     # M0 真实响应（脱敏）
│   │   └── qryImportantData.missing.json    # 缺节点 fixture（N10）
│   ├── token_v2.json             # 运行产物，gitignore，chmod 600
│   └── .env                      # 服务密码等，gitignore，chmod 600
└── android/
    ├── settings.gradle.kts       # §1.5
    ├── build.gradle.kts          # §1.5
    ├── gradle.properties         # §1.6
    ├── gradle/
    │   ├── libs.versions.toml    # §1.4
    │   └── wrapper/              # 由 §1.8 命令生成（gradle-wrapper.jar/properties）
    ├── gradlew / gradlew.bat
    ├── local.properties          # sdk.dir，gitignore
    └── app/
        ├── build.gradle.kts      # §1.5
        ├── proguard-rules.pro    # §1.6
        └── src/
            ├── main/
            │   ├── AndroidManifest.xml          # §1.5
            │   ├── java/com/keke/telecomflow/   # §2
            │   └── res/{values,xml,drawable}/   # §1.5 / §6.6
            ├── test/java/com/keke/telecomflow/       # 9.1 单测（纯 JVM）
            └── androidTest/java/com/keke/telecomflow/ # 9.2 instrumentation
```

### 1.3 版本与依赖（唯一出处，M0 已实测写死）

版本号唯一出处是 `android/gradle/libs.versions.toml` 的 `[versions]`，下表是它的实测依据与固定值；改版本只改 toml，再回填本节。

| catalog 键 | 固定版本 | 覆盖 artifact | 定版依据（M0 实测） |
|---|---|---|---|
| `agp` | `9.5.3` | `com.android.application` | 依赖侧强制下限：`androidx.compose.ui:ui-android:1.13.0`、`material3:1.5.0`、`androidx.core:core-ktx:1.19.0`、`lifecycle-runtime-compose:2.11.1` 的 aar-metadata 要求 **AGP ≥ 9.1.0**，AGP 8.13.2 实测在该检查处失败；8.14.x 不存在（8.x 最后一条是 8.13.2）。AGP 9.5.3 需 Gradle 9.8.0 |
| `kotlin` | `2.5.0` | `org.jetbrains.kotlin.plugin.compose`、`org.jetbrains.kotlin.plugin.serialization` | AGP 9 内置 Kotlin（`org.jetbrains.kotlin.android` 已不能再应用，捆上即报「no longer required since AGP 9.0」），因此只剩两个编译器子插件需要版本，且必须同版本 |
| `serialization` | `1.13.0` | `org.jetbrains.kotlinx:kotlinx-serialization-json` | Kotlin 2.5.0 兼容线的最新稳定版 |
| `composeBom` | `2026.11.01` | `androidx.compose:compose-bom` | 提供 compose `ui`/`foundation` 1.13.0 与 `material3` 1.5.0 稳定版 |
| `androidx` | `1.13.0` | `androidx.activity:activity-compose` | activity ≥ 1.9 约束内的最新稳定版 |
| `lifecycle` | `2.11.1` | `androidx.lifecycle:lifecycle-runtime-compose` | lifecycle ≥ 2.8 约束内的最新稳定版（与 activity 不同版本号，故单独一个 version 项） |
| `glance` | `1.2.0` | `androidx.glance:glance-appwidget` | ≥ 1.0 约束内的最新稳定版，与 compose 1.13.0 runtime 同批 |
| `work` | `2.12.0` | `androidx.work:work-runtime-ktx` | ≥ 2.8 约束内的最新稳定版（`APPEND_OR_REPLACE` / `UPDATE` 均在） |
| `datastore` | `1.3.0` | `androidx.datastore:datastore-preferences`、`:datastore-preferences-core`（仅 test） | ≥ 1.1 约束内的最新稳定版 |

**编译 SDK 口径**：`compileSdk = 37` 保持 PLAN 口径不变；上述依赖要求 `minCompileSdk 37.1+`，因此 `:app` 额外写 `compileSdkMinor = 2`，解析到 `platforms/android-37.2`（toolchain 内真实目录）。若将来要回到 `37.0`，必须同步降级 compose BOM / lifecycle / core-ktx 到「要求 ≤ 37.0」的那一档。

固定不占位的版本（已确认为真实稳定线，M0 不再改）：`okhttp = 4.12.0`（4.x 收官版，Kotlin 2.x 兼容）、`junit = 4.13.2`、`androidx.test:runner = 1.6.2`、`androidx.test.ext:junit = 1.2.1`。

依赖清单**只允许**本地开发库：OkHttp、kotlinx.serialization、Compose BOM、Glance、WorkManager、DataStore。依赖纪律（`PLAN.md` §12.2）：图标只用 `material-icons-core` 或自绘 vector，不引扩展图标包；不引第三方云端配置/统计/推送/广告类 SDK；不做 DI 框架，容器手写。

### 1.4 `android/gradle/libs.versions.toml`（全文）

```toml
[versions]
agp = "9.5.3"
kotlin = "2.5.0"
serialization = "1.13.0"
composeBom = "2026.11.01"
androidx = "1.13.0"
lifecycle = "2.11.1"
glance = "1.2.0"
work = "2.12.0"
datastore = "1.3.0"

okhttp = "4.12.0"
junit = "4.13.2"
androidxTestRunner = "1.6.2"
androidxTestExtJunit = "1.2.1"

[libraries]
compose-bom = { module = "androidx.compose:compose-bom", version.ref = "composeBom" }
compose-ui = { module = "androidx.compose.ui:ui" }
compose-ui-graphics = { module = "androidx.compose.ui:ui-graphics" }
compose-ui-tooling = { module = "androidx.compose.ui:ui-tooling" }
compose-ui-tooling-preview = { module = "androidx.compose.ui:ui-tooling-preview" }
compose-foundation = { module = "androidx.compose.foundation:foundation" }
compose-material3 = { module = "androidx.compose.material3:material3" }

activity-compose = { module = "androidx.activity:activity-compose", version.ref = "androidx" }
lifecycle-runtime-compose = { module = "androidx.lifecycle:lifecycle-runtime-compose", version.ref = "lifecycle" }

glance-appwidget = { module = "androidx.glance:glance-appwidget", version.ref = "glance" }
work-runtime-ktx = { module = "androidx.work:work-runtime-ktx", version.ref = "work" }
datastore-preferences = { module = "androidx.datastore:datastore-preferences", version.ref = "datastore" }
datastore-preferences-core = { module = "androidx.datastore:datastore-preferences-core", version.ref = "datastore" }

okhttp = { module = "com.squareup.okhttp3:okhttp", version.ref = "okhttp" }
kotlinx-serialization-json = { module = "org.jetbrains.kotlinx:kotlinx-serialization-json", version.ref = "serialization" }

junit = { module = "junit:junit", version.ref = "junit" }
androidx-test-runner = { module = "androidx.test:runner", version.ref = "androidxTestRunner" }
androidx-test-ext-junit = { module = "androidx.test.ext:junit", version.ref = "androidxTestExtJunit" }

[plugins]
android-application = { id = "com.android.application", version.ref = "agp" }
kotlin-compose = { id = "org.jetbrains.kotlin.plugin.compose", version.ref = "kotlin" }
kotlin-serialization = { id = "org.jetbrains.kotlin.plugin.serialization", version.ref = "kotlin" }
```

### 1.5 Gradle 配置与 Manifest（全文）

**`android/settings.gradle.kts`**

```kotlin
pluginManagement {
    repositories {
        google { content { includeGroupByRegex("com\\.android.*"); includeGroupByRegex("com\\.google.*"); includeGroupByRegex("androidx.*") } }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "telecom-flow"
include(":app")
```

**`android/build.gradle.kts`**（根）

```kotlin
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
```

AGP 9 起 Kotlin 支持内置（`org.jetbrains.kotlin.android` 一旦应用即报「no longer required since AGP 9.0」），因此插件表只有 `com.android.application` + 两个编译器子插件。

**`android/app/build.gradle.kts`**

```kotlin
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.keke.telecomflow"
    compileSdk = 37
    compileSdkMinor = 2      // compose 1.13 / lifecycle 2.11 / core-ktx 1.19 的 aar-metadata 要求 minCompileSdk 37.1+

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
```

**`android/app/src/main/AndroidManifest.xml`**

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
    <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <uses-permission android:name="android.permission.SCHEDULE_EXACT_ALARM" />

    <application
        android:name=".TelecomFlowApp"
        android:allowBackup="false"
        android:dataExtractionRules="@xml/data_extraction_rules"
        android:fullBackupContent="false"
        android:icon="@drawable/ic_launcher"
        android:label="@string/app_name"
        android:supportsRtl="false"
        android:usesCleartextTraffic="false"
        android:theme="@style/Theme.TelecomFlow">

        <activity
            android:name=".MainActivity"
            android:exported="true"
            android:launchMode="singleTop"
            android:windowSoftInputMode="adjustResize">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>

        <!-- 主通道：alarm 到点 → 过闸门 + enqueue + 无条件重排（§5.3） -->
        <receiver
            android:name=".alarm.AlarmReceiver"
            android:exported="false">
            <intent-filter>
                <action android:name="com.keke.telecomflow.action.REFRESH_ALARM" />
            </intent-filter>
        </receiver>

        <!-- 开机 / 安装替换：重建 alarm + periodic，再 enqueue 一次 BOOT 刷新（§5.3） -->
        <receiver
            android:name=".alarm.BootReceiver"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.BOOT_COMPLETED" />
                <action android:name="android.intent.action.MY_PACKAGE_REPLACED" />
                <action android:name="android.intent.action.QUICKBOOT_POWERON" />
            </intent-filter>
        </receiver>

        <!-- 通知「刷新」action 与小组件刷新键：不启动 App，直接 MANUAL 入队（§6.5 / §6.6） -->
        <receiver
            android:name=".alarm.ManualRefreshReceiver"
            android:exported="false">
            <intent-filter>
                <action android:name="com.keke.telecomflow.action.MANUAL_REFRESH" />
            </intent-filter>
        </receiver>

        <!-- 精确闹钟授权变化：重排下次 alarm（§7.7） -->
        <receiver
            android:name=".alarm.ExactAlarmPermissionReceiver"
            android:exported="false">
            <intent-filter>
                <action android:name="android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED" />
            </intent-filter>
        </receiver>

        <receiver
            android:name=".widget.FlowWidgetReceiver"
            android:exported="true"
            android:label="@string/widget_label">
            <intent-filter>
                <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
            </intent-filter>
            <meta-data
                android:name="android.appwidget.provider"
                android:resource="@xml/flow_widget_info" />
        </receiver>

    </application>
</manifest>
```

**`android/app/src/main/res/xml/flow_widget_info.xml`**

```xml
<?xml version="1.0" encoding="utf-8"?>
<appwidget-provider xmlns:android="http://schemas.android.com/apk/res/android"
    android:description="@string/widget_description"
    android:initialLayout="@layout/glance_default_loading_layout"
    android:minWidth="110dp"
    android:minHeight="40dp"
    android:minResizeWidth="110dp"
    android:minResizeHeight="40dp"
    android:targetCellWidth="2"
    android:targetCellHeight="1"
    android:resizeMode="horizontal|vertical"
    android:updatePeriodMillis="0"
    android:widgetCategory="home_screen" />
```

**`android/app/src/main/res/xml/data_extraction_rules.xml`**

```xml
<?xml version="1.0" encoding="utf-8"?>
<data-extraction-rules>
    <cloud-backup>
        <exclude domain="file" path="datastore/auth.preferences_pb" />
    </cloud-backup>
    <device-transfer>
        <exclude domain="file" path="datastore/auth.preferences_pb" />
    </device-transfer>
</data-extraction-rules>
```

`updatePeriodMillis="0"` 表示系统不重复调度，刷新只由 `RefreshWorker` 主动 `updateAll()`（§6.6）。`allowBackup="false"` + 上面的 `data_extraction_rules` 共同保证 Keystore 密文不随备份迁移（N7）。

**`res/values/strings.xml`**

```xml
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">电信流量助手</string>
    <string name="widget_label">流量卡片</string>
    <string name="widget_description">桌面显示剩余通用流量与末次更新时间</string>
</resources>
```

**`res/values/themes.xml`**

```xml
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <style name="Theme.TelecomFlow" parent="android:Theme.Material.NoActionBar">
        <item name="android:windowBackground">@android:color/background_dark</item>
        <item name="android:statusBarColor">@android:color/transparent</item>
        <item name="android:navigationBarColor">@android:color/transparent</item>
        <item name="android:windowLightStatusBar">false</item>
    </style>
</resources>
```

**`res/drawable/ic_launcher.xml`**（48dp 简单 vector，占位图标，M1 可换成正式图）

```xml
<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="48dp"
    android:height="48dp"
    android:viewportWidth="48"
    android:viewportHeight="48">
    <path
        android:fillColor="#FF1565C0"
        android:pathData="M24,4A20,20 0 1,0 24,44A20,20 0 1,0 24,4Z" />
    <path
        android:fillColor="#FFFFFFFF"
        android:pathData="M14,28h6v8h-6zM21,22h6v14h-6zM28,14h6v22h-6z" />
</vector>
```

**`res/drawable/ic_refresh.xml`**（24dp vector，小组件刷新热区图标）

```xml
<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:height="24dp"
    android:viewportWidth="24"
    android:viewportHeight="24"
    android:tint="#FFFFFFFF">
    <path
        android:fillColor="#FFFFFFFF"
        android:pathData="M17.65,6.35C16.2,4.9 14.21,4 12,4c-4.42,0 -7.99,3.58 -8,8s3.58,8 8,8c3.73,0 6.84,-2.55 7.73,-6h-2.08c-0.82,2.33 -3.04,4 -5.65,4 -3.31,0 -6,-2.69 -6,-6s2.69,-6 6,-6c1.66,0 3.14,0.69 4.22,1.78L13,11h7V4l-2.35,2.35z" />
</vector>
```

### 1.6 `gradle.properties` 与 `proguard-rules.pro`（全文）

**`android/gradle.properties`**

```properties
org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8
org.gradle.parallel=true
org.gradle.caching=true
org.gradle.configuration-cache=false

android.useAndroidX=true
android.nonTransitiveRClass=true

kotlin.code.style=official
kotlin.incremental=true
```

`BuildConfig` 只由 `app` 模块显式开启（§1.5）。AGP 9 已移除 `android.defaults.buildfeatures.buildconfig` 且默认即 `false`，故不再写该行（写了只会在每次构建时打废弃警告）。`configuration-cache=false` 避免 AGP 与 Glance 插件的缓存不兼容问题（M0 若确认可用再开）。

**`android/app/proguard-rules.pro`**

```proguard
# kotlinx.serialization：@Serializable 类的合成 serializer 与 Companion 必须保留
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class **$$serializer { *; }
-keepclasseswithmembers class ** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.keke.telecomflow.**$$serializer { *; }
-keepclassmembers class com.keke.telecomflow.data.model.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp / Okio：反射与平台探测
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-keepclassmembers class okhttp3.internal.platform.** { *; }

# Glance / Compose：Glance 通过反射找 AppWidget 入口与 ActionCallback
-keep class androidx.glance.appwidget.** { *; }
-keep class com.keke.telecomflow.widget.** { *; }
-dontwarn androidx.compose.**

# WorkManager：Worker 由类名反射实例化
-keep class * extends androidx.work.ListenableWorker { <init>(...); }
-keepnames class com.keke.telecomflow.worker.RefreshWorker
```

R8 裁剪 `kotlinx.serialization` 是本项目最常见的体积门禁崩溃点，规则已在 §11 风险表登记排查顺序。

### 1.7 `.gitignore`（仓库根，全文）

```gitignore
# 构建产物
build/
.gradle/
.kotlin/
*.apk
*.aab
*.ap_
*.dex

# 本地环境
local.properties
.idea/
*.iml
.DS_Store

# 凭据与密钥（绝不入库）
*.jks
*.keystore
keystore.properties
tools/token_v2.json
tools/.env
token_v2.json
.env

# 运行时缓存
cache/
last_raw.json

# 设备日志
*.log
logcat*.txt
```

### 1.8 首构建自检命令与期望

```bash
# 0) 唯一入口：source 一次，钉好 JAVA_HOME(21) / ANDROID_HOME(toolchain/sdk) / GRADLE_USER_HOME(toolchain/gradle)
source $ANDROID_TOOLCHAIN_HOME/env.sh
echo "$ANDROID_HOME $JAVA_HOME $GRADLE_USER_HOME"      # 三个都必须指向 android-toolchain

# 1) 平台：toolchain 已有 android-37.2（真实目录）与 android-37 软链，无需再装
ls "$ANDROID_HOME/platforms"

# 2) wrapper 已入库（gradle-wrapper.properties 钉 9.8.0），发行版在 toolchain/gradle 缓存里
grep distributionUrl android/gradle/wrapper/gradle-wrapper.properties

# 3) 首构建（gw = 统一入口，自带 --project-cache-dir toolchain/project-cache/<basename>）
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:assembleDebug

# 4) M0 两个时间单测
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android \
  :app:testDebugUnitTest --tests "com.keke.telecomflow.core.ShiftTest" --tests "com.keke.telecomflow.core.TimestampTest"

# 5) 装机（真机 vivo V2609A / Android 17，env.sh 里的 ANDROID_SERIAL 是旧机，必须显式 -s）
adb devices -l                                            # 期望 10AG960U320021M device
adb -s 10AG960U320021M install -r android/app/build/outputs/apk/debug/app-debug.apk
```

不要用工程内 `./gradlew` 直连、不要把 `~/.gradle` / `~/Library/Android/sdk` / 系统 JDK 当入口：`gw` 已把 SDK、JDK、依赖与工程缓存统一收进 `android-toolchain`。构建产物仍落在工程内 `android/app/build/`。

失败模式与排查顺序（从上到下逐条排除）：

| 报错关键字 | 原因 | 处理 |
|---|---|---|
| `Failed to find target with hash string 'android-37'` | 平台目录不在 `$ANDROID_HOME/platforms` | 第 1 步核对；本机已有 `android-37.2` + `android-37 -> android-37.0` 软链 |
| `SDK location not found` | `local.properties` 缺失或 `sdk.dir` 指错 | 写 `sdk.dir=$ANDROID_TOOLCHAIN_HOME/sdk`（§1.1，该文件不入库） |
| `requires Java ...` / `Unsupported class file major version` | 没 source `env.sh`，用了系统 JDK 17 | `source $ANDROID_TOOLCHAIN_HOME/env.sh` 后用 `gw` 构建（JDK 21） |
| `compileSdk 37 requires AGP ...` / `requires Android Gradle plugin version X` | AGP 太旧 | 提升 `agp`（catalog 键，当前 9.5.3）；AGP 9.x 必须配 Gradle 9.8.0 |
| `Could not find androidx.glance:glance-appwidget` | catalog 版本写错或仓库未命中 | 先确认 `google()` 在 `settings.gradle.kts` 内；核对 `glance` 版本是否为已发布稳定版 |
| `Unresolved reference: actionRunCallback` / `ActionCallback` | Glance 版本低于 1.0 或跨大版本 API 改名 | 升到 `glance` 约束允许的最新的稳定线 |
| `Permission denied` / `gradlew: command not found` | wrapper 丢失或不可执行 | 重新生成 wrapper（`gradle wrapper --gradle-version 9.8.0 --distribution-type bin`），gw 用 `sh ./gradlew` 调用，不依赖可执行位 |
| 构建卡在下载 | 无网络或代理 | `gradle-9.8.0-bin` 已在 `$GRADLE_USER_HOME/wrapper/dists` 缓存，可先加 `--offline` 验证配置 |

首构建通过判据：`app/build/outputs/apk/debug/app-debug.apk` 存在，`adb install -r` 成功，冷启动进首页不崩。

---

## 2. 包结构与文件清单

源码根 `android/app/src/main/java/com/keke/telecomflow/`。每个文件一句话职责；🡒 表示允许的依赖方向（只允许指向右侧，反向依赖视为设计错误）。

| 文件 | 职责 | 依赖方向 |
|---|---|---|
| `TelecomFlowApp.kt` | `Application`：建 `AppGraph`、IO 协程触发 `recoverIfNeeded()` 与 `ensurePeriodic()`（回连回调随 `NetworkMonitor` 一起待 M2 尾巴落地） | 🡒 `AppGraph`、`ScheduleStateStore`、`WorkEnqueuer` |
| `AppGraph.kt` | 手写容器：DataStore / Store / Api / Scheduler / Coordinator 一次性装配，无 DI 框架 | 🡒 全部下层 |
| `MainActivity.kt` | edge-to-edge 宿主、Compose 导航、`POST_NOTIFICATIONS` 仅前台申请 | 🡒 `ui/*`、`AppGraph` |
| `core/Consts.kt` | 全部常量唯一出处（附录 B） | 无 |
| `core/AppClock.kt` | `AppClock` 接口 + `SystemAppClock`，测试注入固定时钟 | 🡒 `java.time` |
| `core/TimeUtil.kt` | `CN_ZONE`、`isQuietHours`、`nextQuietEnd`、`shift`（凯撒 +2） | 无 |
| `core/NetworkState.kt` | `isOnline()` 快照：`activeNetwork` + `NET_CAPABILITY_INTERNET` | 🡒 Android SDK |
| `data/DataStores.kt` | 4 个 `preferencesDataStore` 委托（`flow` / `schedule` / `auth` / `daily`） | 🡒 DataStore |
| `data/model/Models.kt` | 6 个 `@Serializable` 模型（§3.1） | 无 |
| `data/serial/TimeSerializers.kt` | `Instant` / `LocalDate` / `Duration` 的 `KSerializer`（§3.2） | 🡒 `java.time` |
| `data/serial/AppJson.kt` | 全局 `Json` 配置（宽松解析、保留 null） | 🡒 序列化器 |
| `data/CredentialRepository.kt` | 凭据读写接口（`read/write/clear`），便于单测注入假实现 | 无 |
| `data/AuthStore.kt` | Keystore AES-GCM 加解密 + 原子写 + 损坏恢复（§3.3） | 🡒 `DataStores`、`serial` |
| `data/PayloadParser.kt` | v2 payload 校验决策表 → `ImportResult`（§3.4） | 🡒 `model`、`serial` |
| `data/FlowParser.kt` | 响应 → `FlowSummary`，未知节点落 null，`flowList` 四分支（§4.3） | 🡒 `model` |
| `data/ScheduleStateStore.kt` | 调度状态读写 + 幂等启动恢复 + `Mutex`（§3.5） | 🡒 `DataStores`、`serial` |
| `data/FlowStore.kt` | `FlowSummary` 整体读写（单 JSON 值） | 🡒 `DataStores` |
| `data/SnapshotStore.kt` | `DailySnapshot` 缓冲规则 + 趋势纯函数（§3.6） | 🡒 `model`、`DataStores` |
| `cache/RawCache.kt` | 受 `RAW_CACHE_ENABLED` 控制的原始响应落盘（§3.7） | 🡒 `BuildConfig` |
| `net/ApiOutcome.kt` | 响应分类 sealed + 错误码映射（§4.2） | 无 |
| `net/RequestBuilder.kt` | 纯函数构造请求体与 `timestamp()`（§4.1） | 🡒 `model`、`core` |
| `net/TelecomApi.kt` | OkHttp 调用 + `classify()` 纯函数（§4.1） | 🡒 `ApiOutcome`、`RequestBuilder` |
| `net/NetworkMonitor.kt` | `registerDefaultNetworkCallback` → `CONNECTIVITY` 回连补刷（§4.5） | 🡒 `RefreshCoordinator` |
| `worker/RefreshGate.kt` | `Trigger` / `Reason` / `Verdict` / `shouldRun`（§5.1） | 🡒 `model`、`core` |
| `worker/Backoff.kt` | `effectiveInterval` / `onOnlineFailure` / `onSuccess`（§5.5） | 🡒 `model` |
| `worker/RefreshEnqueuer.kt` | 入队缝接口（`enqueueOnce` / `ensurePeriodic`），单测注入 fake | 无 |
| `worker/WorkEnqueuer.kt` | unique work 名、`KEEP` / `APPEND_OR_REPLACE`、periodic `UPDATE` 与 15 分钟硬下限（§5.6） | 🡒 WorkManager、`RefreshEnqueuer` |
| `worker/RefreshCoordinator.kt` | 初判 + 权威闸门 + POST + 落盘顺序 + 收尾（§5.4）；不持有尚未落地的 snapshot/raw/widget | 🡒 上述 + `net`、`notify`、`data` |
| `worker/RefreshWorker.kt` | `CoroutineWorker` 薄壳，读 input trigger 转发给 Coordinator | 🡒 `RefreshCoordinator` |
| `alarm/AlarmScheduler.kt` | 唯一 alarm 出口、`nextAlarmCandidate`、PendingIntent（§5.2） | 🡒 `ScheduleStateStore` |
| `alarm/AlarmReceiver.kt` | `goAsync` + `Dispatchers.IO` + `finally` 重排（§5.3） | 🡒 `RefreshCoordinator`、`AlarmScheduler` |
| `alarm/BootReceiver.kt` | 开机/替换：重建 alarm + periodic + `BOOT` 入队（§5.3） | 🡒 同上 |
| `alarm/ManualRefreshReceiver.kt` | 通知 action / 小组件键的 `MANUAL` 入队（§6.5） | 🡒 `RefreshCoordinator` |
| `alarm/ExactAlarmPermissionReceiver.kt` | 精确闹钟授权变化 → 重排（§7.7） | 🡒 `AlarmScheduler` |
| `plan/PlanCalculator.kt` | 状态等级、日均、预测、断开日文案（§7） | 🡒 `model` |
| `notify/RefreshNotifier.kt` | 通知出口接口 + `notifyAction` 三态判定（开关/权限）（§6.5） | 🡒 `model` |
| `notify/OngoingNotifier.kt` | 常驻通知（channel、`setOngoing`、刷新 action、降级）（§6.5） | 🡒 `model`、`ui/Format` |
| `widget/FlowWidget.kt` | Glance 卡片 2×1 / 4×1 + 2 热区（§6.6） | 🡒 `model`、`ui/Format` |
| `widget/FlowWidgetReceiver.kt` | `GlanceAppWidgetReceiver` + `WidgetUpdater`（`updateAll` 入口） | 🡒 `FlowWidget` |
| `widget/WidgetRefreshCallback.kt` | 小组件刷新键的 `ActionCallback`（静默 MANUAL） | 🡒 `RefreshCoordinator` |
| `res/values/strings.xml` | `app_name` / `widget_label` / `widget_description` | — |
| `res/values/themes.xml` | `Theme.TelecomFlow`（Compose 宿主主题） | — |
| `res/drawable/ic_launcher.xml` / `ic_refresh.xml` | 应用图标与小组件刷新图标（自绘 vector） | — |
| `ui/AppRoot.kt` | 三页导航、状态收集、通知权限与设置回调装配（§6.1） | 🡒 `ui/*`、`AppGraph` |
| `ui/Theme.kt` | Material3 主题（与状态色一致） | 🡒 Compose |
| `ui/HomeScreen.kt` | 首页组件树 + 0/null 渲染矩阵（§6.2） | 🡒 `model`、`PlanCalculator` |
| `ui/ImportScreen.kt` | 粘贴框 + 即时校验 + 剪贴板清理（§6.3） | 🡒 `PayloadParser`、`AuthStore` |
| `ui/SettingsScreen.kt` | 间隔 / 静默 / 通知 / 精确闹钟 / 重导入 / 白名单引导（§6.4） | 🡒 `ScheduleStateStore` |
| `ui/Format.kt` | KB→GB/MB、分钟、陈旧度、百分比格式化（纯函数，UI 与组件共用） | 无 |

依赖方向唯一例外：`net/NetworkMonitor.kt` 会调用 `RefreshCoordinator.request(Trigger.CONNECTIVITY)`，这是全文唯一一处「下层指向 `worker/`」的引用，只做触发、不读调度状态。

目录与 `PLAN.md` §16.1 的对应关系：`alarm/`、`worker/`、`data/`、`cache/`、`notify/`、`widget/`、`ui/` 保持一致；本文额外拆出 `core/`（常量与时间工具）、`net/`（网络）、`plan/`（计算层）、`data/serial/`（序列化器），`model/` 放在 `data/model/` 下。

---

## 3. 数据层

### 3.1 模型（全文）

**`data/model/Models.kt`**

```kotlin
package com.keke.telecomflow.data.model

import com.keke.telecomflow.data.serial.DurationMillisSerializer
import com.keke.telecomflow.data.serial.InstantIso8601Serializer
import com.keke.telecomflow.data.serial.LocalDateYmdSerializer
import com.keke.telecomflow.data.serial.NullableInstantSerializer
import kotlinx.serialization.Serializable
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

@Serializable
data class RequestConsts(
    val source: String,
    val sourcePassword: String,
    val shopId: String,
)

@Serializable
data class AuthCredential(
    val phone: String,
    val token: String,
    val provinceCode: String,
    val cityCode: String,
    val clientType: String,                 // 导入时已解析为最终有效值
    val userAgent: String,                  // 同上
    val consts: RequestConsts,              // 同上
    @Serializable(with = InstantIso8601Serializer::class) val at: Instant,          // payload 的 at（带 offset 解析）
    @Serializable(with = InstantIso8601Serializer::class) val importedAt: Instant,  // 仅 UI 展示「已使用 x 天」
    val importId: String,                   // App 生成，每次有效导入一个新 UUID
)

@Serializable
data class FlowItem(
    val title: String,
    val leftTitle: String,
    val leftTitleHh: String?,
    val rightTitle: String,
    val rightTitleHh: String?,
    val rightTitleEnd: String?,
    val usedKb: Long?,
    val balanceKb: Long?,
    val totalKb: Long?,
)

@Serializable
data class FlowSummary(
    val phone: String,
    val balanceYuan: String?,               // 接口原样字符串；缺失 null，不写 "0"
    val voiceUsedMin: Int?,
    val voiceTotalMin: Int?,
    val voiceBalanceMin: Int?,
    val commonUsedKb: Long?,
    val commonBalanceKb: Long?,
    val commonOverKb: Long?,
    val totalAmountUsedKb: Long?,
    val totalAmountBalanceKb: Long?,
    val totalAmountOverKb: Long?,
    val specialUsedKb: Long?,
    val specialBalanceKb: Long?,
    val smsLeft: Int?,                      // null = 运营商未提供
    // PLAN v1.4 口径：语音主显示取「通用语音」，欠费取 arrear；四个新字段全部可空默认 null（旧数据反序列化不崩）
    val arrearYuan: String? = null,
    val voiceGeneralBalanceMin: Int? = null,
    val voiceGeneralUsedMin: Int? = null,
    val voiceDedicatedBalanceMin: Int? = null,
    val items: List<FlowItem>,
    @Serializable(with = InstantIso8601Serializer::class) val fetchedAt: Instant,   // UI 镜像，不参与闸门
) {
    // 计算属性：输入不齐为 null，不落盘（kotlinx.serialization 不序列化 getter）
    val commonTotalKb: Long?
        get() = if (commonUsedKb != null && commonBalanceKb != null) commonUsedKb + commonBalanceKb else null

    val totalAmountTotalKb: Long?
        get() = if (totalAmountUsedKb != null && totalAmountBalanceKb != null) totalAmountUsedKb + totalAmountBalanceKb else null
}

/**
 * first-of-day 不可变：同一 date 只保留当天首次成功写入的那条。
 * at 是采样时刻，供 §3.6 的日差窗口与归一化使用。
 */
@Serializable
data class DailySnapshot(
    @Serializable(with = LocalDateYmdSerializer::class) val date: LocalDate,
    @Serializable(with = InstantIso8601Serializer::class) val at: Instant,
    val commonUsedKb: Long,
    val commonBalanceKb: Long,
    val totalAmountUsedKb: Long,
)

/**
 * 调度状态：闸门唯一状态源（PLAN §7.8）。
 * 末尾四个字段是设置镜像，与调度字段同文件（保持 4 个 preferences_pb 不变）。
 */
@Serializable
data class ScheduleState(
    @Serializable(with = NullableInstantSerializer::class) val lastAttemptAt: Instant? = null,
    @Serializable(with = NullableInstantSerializer::class) val lastSuccessAt: Instant? = null,
    val failStreak: Int = 0,
    @Serializable(with = DurationMillisSerializer::class) val baseInterval: Duration = Duration.ofMinutes(15),
    @Serializable(with = NullableInstantSerializer::class) val nextEligibleAt: Instant? = null,
    val needsReimport: Boolean = false,
    val reimportPrompted: Boolean = false,
    @Serializable(with = NullableInstantSerializer::class) val nextAlarmAt: Instant? = null,
    val acknowledgedImportId: String? = null,
    val quietHoursEnabled: Boolean = true,
    val notificationsEnabled: Boolean = true,
    val exactAlarmEnabled: Boolean = false,
)

/** DataStore 读写用的常量默认值：只在导入时解析一次。 */
object ImportDefaults {
    const val CLIENT_TYPE: String = "#12.2.0#channel50#iPhone 14 Pro#"
    const val USER_AGENT: String = "P216010901"
    const val SOURCE: String = "110003"
    const val SOURCE_PASSWORD: String = "Sid98s"
    const val SHOP_ID: String = "20002"
    const val PAYLOAD_VERSION: Int = 2
}
```

`DailySnapshot` 的 `at` 与 `date` 同时存在是刻意的：`date` 用于自然日差（`ChronoUnit.DAYS.between`），`at` 用于采样间隔窗口与归一化（§3.6）。`FlowSummary.commonTotalKb` / `totalAmountTotalKb` 是计算属性，不落盘（N10：输入不齐必须为 null）。

### 3.2 序列化（全文）

时间 API 统一用 JDK `java.time`，不引入 kotlinx-datetime；因此 `Instant` / `LocalDate` / `Duration` 各配一个自定义 `KSerializer`，见下。

**`data/serial/TimeSerializers.kt`**

```kotlin
package com.keke.telecomflow.data.serial

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.nullable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** Instant ↔ ISO-8601 UTC 字符串（毫秒精度，杜绝亚毫秒抖动影响 30 秒/5 秒比较）。 */
object InstantIso8601Serializer : KSerializer<Instant> {
    private val formatter: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("java.time.Instant", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Instant) {
        encoder.encodeString(formatter.format(value.truncatedTo(ChronoUnit.MILLIS)))
    }

    override fun deserialize(decoder: Decoder): Instant = Instant.parse(decoder.decodeString())
}

/** Instant? ↔ ISO-8601 UTC 字符串或 JSON null。 */
object NullableInstantSerializer : KSerializer<Instant?> {
    private val delegate: KSerializer<Instant> = InstantIso8601Serializer

    override val descriptor: SerialDescriptor = delegate.descriptor.nullable

    override fun serialize(encoder: Encoder, value: Instant?) {
        if (value == null) encoder.encodeNull() else delegate.serialize(encoder, value)
    }

    override fun deserialize(decoder: Decoder): Instant? =
        if (decoder.decodeNotNullMark()) delegate.deserialize(decoder) else {
            decoder.decodeNull()
            null
        }
}

/** LocalDate ↔ yyyy-MM-dd。 */
object LocalDateYmdSerializer : KSerializer<LocalDate> {
    private val formatter: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("java.time.LocalDate", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: LocalDate) {
        encoder.encodeString(formatter.format(value))
    }

    override fun deserialize(decoder: Decoder): LocalDate = LocalDate.parse(decoder.decodeString(), formatter)
}

/** Duration ↔ 毫秒 Long。 */
object DurationMillisSerializer : KSerializer<Duration> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("java.time.Duration", PrimitiveKind.LONG)

    override fun serialize(encoder: Encoder, value: Duration) {
        encoder.encodeLong(value.toMillis())
    }

    override fun deserialize(decoder: Decoder): Duration = Duration.ofMillis(decoder.decodeLong())
}
```

**`data/serial/AppJson.kt`**

```kotlin
package com.keke.telecomflow.data.serial

import kotlinx.serialization.json.Json

/** 全局 JSON 配置：宽松解析（未知字段忽略）、显式输出 null（N10 需要看到 null 而不是缺键）。 */
val AppJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = false
    encodeDefaults = true
    explicitNulls = true
    prettyPrint = false
    allowSpecialFloatingPointValues = false
}
```

DataStore 装配：`auth` / `flow` / `daily` 三个文件各存一个 JSON 字符串（`AppJson` + 上面三个 `KSerializer`），`schedule` 用强类型 key（`stringPreferencesKey` 存 ISO-8601、`longPreferencesKey` 存分钟数），见 §3.5 的字段清单。这样 `pb_state.py` 既能读出 `schedule` 的逐字段值，也能对 `flow` 的 `"commonBalanceKb":null` 做 N10 断言。

`explicitNulls = true` 是 N10 的取证前提：`flow.preferences_pb` 里必须看到 `"commonBalanceKb":null`，而不是缺键。

### 3.3 AuthStore（Keystore AES-GCM，全文）

**`data/CredentialRepository.kt`**

```kotlin
package com.keke.telecomflow.data

import com.keke.telecomflow.data.model.AuthCredential

interface CredentialRepository {
    /** 读取凭据；解密失败时清凭据、标记需重导入，返回 null。 */
    suspend fun read(): AuthCredential?

    suspend fun write(credential: AuthCredential)

    suspend fun clear()
}
```

**`data/AuthStore.kt`**

```kotlin
package com.keke.telecomflow.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.keke.telecomflow.data.model.AuthCredential
import com.keke.telecomflow.data.serial.AppJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.KeyStoreException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class AuthStore(
    private val dataStore: DataStore<Preferences>,
    private val onCorrupted: suspend () -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : CredentialRepository {

    private val mutex = Mutex()

    override suspend fun read(): AuthCredential? = withContext(io) {
        mutex.withLock {
            val blob = dataStore.data.first()[KEY_CIPHER] ?: return@withLock null
            try {
                AppJson.decodeFromString(AuthCredential.serializer(), decrypt(blob))
            } catch (e: AEADBadTagException) {
                Log.w(TAG, "Keystore 解密失败（AEADBadTag），清凭据并标记重导入", e)
                handleCorruption()
                null
            } catch (e: KeyStoreException) {
                Log.w(TAG, "Keystore 不可用，清凭据并标记重导入", e)
                handleCorruption()
                null
            } catch (e: GeneralSecurityException) {
                Log.w(TAG, "解密异常，清凭据并标记重导入", e)
                handleCorruption()
                null
            } catch (e: SerializationException) {
                Log.w(TAG, "凭据反序列化失败，清凭据并标记重导入", e)
                handleCorruption()
                null
            }
        }
    }

    override suspend fun write(credential: AuthCredential) {
        withContext(io) {
            mutex.withLock {
                val plain = AppJson.encodeToString(AuthCredential.serializer(), credential)
                val blob = encrypt(plain)
                dataStore.edit { it[KEY_CIPHER] = blob }   // DataStore 内建原子替换（临时文件 + rename）
            }
        }
    }

    override suspend fun clear() {
        withContext(io) {
            mutex.withLock {
                dataStore.edit { it.remove(KEY_CIPHER) }
            }
        }
    }

    private suspend fun handleCorruption() {
        runCatching { dataStore.edit { it.remove(KEY_CIPHER) } }
        onCorrupted()   // 调用方写 needsReimport=true / reimportPrompted=false / failStreak=0 / nextEligibleAt=null
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        require(iv.size < 256) { "IV 长度异常" }
        val packed = ByteArray(1 + iv.size + ct.size)
        packed[0] = iv.size.toByte()
        System.arraycopy(iv, 0, packed, 1, iv.size)
        System.arraycopy(ct, 0, packed, 1 + iv.size, ct.size)
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    private fun decrypt(blob: String): String {
        val packed = Base64.decode(blob, Base64.NO_WRAP)
        val ivSize = packed[0].toInt() and 0xFF
        val iv = packed.copyOfRange(1, 1 + ivSize)
        val ct = packed.copyOfRange(1 + ivSize, packed.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
        return String(cipher.doFinal(ct), Charsets.UTF_8)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val TAG = "AuthStore"
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val KEY_ALIAS = "telecom_flow_auth"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        val KEY_CIPHER = stringPreferencesKey("credential_cipher")
    }
}
```

要点：

- `read()` 捕获 `AEADBadTagException` / `KeyStoreException`（`PLAN.md` §7.7、N7）→ 清 `auth.preferences_pb` 的密文 + `onCorrupted()` 回调写调度状态，**返回 null**，不抛异常、不崩；Worker 路径与 UI 路径走同一函数，因此后台也不会因坏密文崩溃。
- 写盘用 `DataStore.edit` 的事务语义（单文件原子替换），不需要额外临时文件。
- 明文只在内存里存在；`AuthStore` 不记日志内容，日志只写异常类型。

### 3.4 PayloadParser（v2 校验决策表，全文）

**`data/PayloadParser.kt`**

```kotlin
package com.keke.telecomflow.data

import com.keke.telecomflow.data.model.AuthCredential
import com.keke.telecomflow.data.model.ImportDefaults
import com.keke.telecomflow.data.model.RequestConsts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonElement
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.UUID

sealed interface ImportResult {
    /** 全部通过；warnings 记录「可选字段回落默认值」的逐项提示。 */
    data class Ok(
        val credential: AuthCredential,
        val warnings: List<String>,
    ) : ImportResult

    /** 任一致命项失败：整体拒绝，调用方不得写任何文件。 */
    data class Rejected(
        val reason: RejectReason,
        val field: String?,
        val message: String,
    ) : ImportResult
}

enum class RejectReason { EMPTY, MALFORMED, VERSION, REQUIRED, AT }

object PayloadParser {

    fun parse(text: String, now: Instant): ImportResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return ImportResult.Rejected(RejectReason.EMPTY, null, "内容为空，请粘贴 token_v2.json 全文")
        }
        val root = try {
            Json.parseToJsonElement(trimmed)
        } catch (e: IllegalArgumentException) {
            return ImportResult.Rejected(RejectReason.MALFORMED, null, "不是合法 JSON：${e.message}")
        } as? JsonObject
            ?: return ImportResult.Rejected(RejectReason.MALFORMED, null, "顶层必须是 JSON 对象")

        // 1) v：缺失 / 非整数 / ≠ 2 → 整体拒绝，不猜测解析
        val version = (root["v"] as? JsonPrimitive)?.takeIf { it.isString == false }?.content?.toIntOrNull()
        if (version != ImportDefaults.PAYLOAD_VERSION) {
            return ImportResult.Rejected(
                RejectReason.VERSION,
                "v",
                "payload 版本不支持（需要 v=${ImportDefaults.PAYLOAD_VERSION}，实际 ${root["v"] ?: "缺失"}）",
            )
        }

        // 2) 必填：缺失 / 空串 / 类型错误 → 整体拒绝
        val required = listOf("phone", "token", "provinceCode", "cityCode")
        for (name in required) {
            val value = root.stringOrNull(name)
            if (value.isNullOrEmpty()) {
                return ImportResult.Rejected(RejectReason.REQUIRED, name, "必填字段 $name 缺失或为空")
            }
        }

        // 3) at：必须是带 offset 的合法 ISO-8601，不做「现在」兜底
        val atText = root.stringOrNull("at")
        if (atText.isNullOrEmpty()) {
            return ImportResult.Rejected(RejectReason.AT, "at", "必填字段 at 缺失（需要带 offset 的 ISO-8601）")
        }
        val at = try {
            OffsetDateTime.parse(atText).toInstant()
        } catch (e: DateTimeParseException) {
            return ImportResult.Rejected(RejectReason.AT, "at", "at 不是带 offset 的 ISO-8601：$atText")
        }

        // 4) 可选字段：缺失属正常路径；存在但空串/类型错 → 仅该项回落默认值并提示
        val warnings = mutableListOf<String>()
        val clientType = root.optionalString("clientType", ImportDefaults.CLIENT_TYPE, "clientType", warnings)
        val userAgent = root.optionalString("userAgent", ImportDefaults.USER_AGENT, "userAgent", warnings)
        val constsObject = root["consts"] as? JsonObject
        if (constsObject == null && root.containsKey("consts")) {
            warnings += "consts 不是对象，source / sourcePassword / shopId 全部回落默认值"
        }
        val source = constsObject.optionalString("source", ImportDefaults.SOURCE, "consts.source", warnings)
        val sourcePassword = constsObject.optionalString(
            "sourcePassword", ImportDefaults.SOURCE_PASSWORD, "consts.sourcePassword", warnings,
        )
        val shopId = constsObject.optionalString("shopId", ImportDefaults.SHOP_ID, "consts.shopId", warnings)

        val credential = AuthCredential(
            phone = root.stringOrNull("phone")!!,   // 明文入库；account / userLoginName 只在请求构造时 shift(+2)
            token = root.stringOrNull("token")!!,
            provinceCode = root.stringOrNull("provinceCode")!!,
            cityCode = root.stringOrNull("cityCode")!!,
            clientType = clientType,
            userAgent = userAgent,
            consts = RequestConsts(source = source, sourcePassword = sourcePassword, shopId = shopId),
            at = at,
            importedAt = now,
            importId = UUID.randomUUID().toString(),   // 只在 Ok 分支生成（N8：无效导入不产生 importId）
        )
        return ImportResult.Ok(credential, warnings)
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject?.optionalString(
        key: String,
        fallback: String,
        label: String,
        warnings: MutableList<String>,
    ): String {
        val raw: JsonElement? = this?.get(key)
        if (raw == null) return fallback                       // 缺失：正常路径，不提示
        val primitive = raw as? JsonPrimitive
        if (primitive == null || !primitive.isString) {
            warnings += "$label 类型错误，已回落默认值"
            return fallback
        }
        if (primitive.content.isEmpty()) {
            warnings += "$label 为空串，已回落默认值"
            return fallback
        }
        return primitive.content
    }
}
```

导入落地顺序（唯一，对应 `PLAN.md` §5.5 与 §8 的数据流 1；实际实现见 §6.3 的 `ImportScreen`）：

1. `PayloadParser.parse(text, now)` 返回 `Rejected` → 只展示错误，**不写任何文件**（N8）。
2. 返回 `Ok(credential, warnings)` → `authStore.write(credential)`（AES-GCM + DataStore 原子写）。
3. 再 `scheduleStore.update { it.copy(needsReimport=false, reimportPrompted=false, failStreak=0, nextEligibleAt=null, acknowledgedImportId=credential.importId) }`。
4. `alarmScheduler.schedule()` 让下一次 alarm 立即恢复出网。
5. 主剪贴板文本与刚导入 JSON 全等时才 `clearPrimaryClip()`（P10）。
6. `warnings` 逐项展示（哪些可选字段回落了默认值）。

两个 DataStore 文件非原子，两步之间崩溃由 §3.5 的幂等恢复兜底（`PLAN.md` §8 启动恢复规则）。无效 payload 在**任何写入之前**整体拒绝，旧凭据逐字节不变（N8）。

`phone` 明文入库（`PLAN.md` §17 样例即明文，§5.5 只用于展示确认）；`account` / `userLoginName` 只在请求构造时 `shift(+2)`（`PLAN.md` §5.2），`ShiftTest` 用双向向量钉住这一处。

### 3.5 ScheduleStateStore（幂等恢复 + 事务读写，全文）

**`data/ScheduleStateStore.kt`**

```kotlin
package com.keke.telecomflow.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.model.ScheduleState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

interface ScheduleStateRepository {
    suspend fun load(): ScheduleState
    suspend fun update(transform: (ScheduleState) -> ScheduleState): ScheduleState
    suspend fun recoverIfNeeded(): ScheduleState

    /** Keystore 解密失败时的复位；不走恢复互斥锁，见类注释。 */
    suspend fun markAuthCorrupted()
}

/**
 * 调度状态唯一读写点（PLAN §7.8）。
 *
 * 启动恢复是**权威兜底**：`load()` 内部先跑同一个幂等恢复，因此后台 alarm / Worker
 * 即使从不启动 Activity 也能完成恢复（N12）。恢复本体由一个进程内 Mutex 串行 + 原子标志短路。
 *
 * `markAuthCorrupted()` 刻意绕过该 Mutex：它由 AuthStore.read() 的损坏分支回调，
 * 而 read() 本身可能正被 recoverIfNeeded() 调用，走同一把锁会自锁。它只做一次
 * DataStore 事务（DataStore 自带串行化），语义与恢复一致。
 */
class ScheduleStateStore(
    private val dataStore: DataStore<Preferences>,
    private val credentialImportId: suspend () -> String?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ScheduleStateRepository {

    private val recoveryMutex = Mutex()
    private val recovered = AtomicBoolean(false)

    /** UI 只读流：不参与闸门判定，仅渲染。 */
    val state: Flow<ScheduleState> = dataStore.data.map { read(it) }

    override suspend fun load(): ScheduleState = withContext(io) {
        recoverIfNeeded()
        read()
    }

    override suspend fun recoverIfNeeded(): ScheduleState = withContext(io) {
        if (recovered.get()) return@withContext read()
        recoveryMutex.withLock {
            if (!recovered.get()) {
                val importId = credentialImportId()
                if (importId != null) {
                    dataStore.edit { prefs ->
                        val current = read(prefs)
                        if (current.acknowledgedImportId != importId) {
                            // 「有效导入后复位」（PLAN §8）：不做任何时间戳比较
                            write(
                                prefs,
                                current.copy(
                                    needsReimport = false,
                                    reimportPrompted = false,
                                    failStreak = 0,
                                    nextEligibleAt = null,
                                    acknowledgedImportId = importId,
                                ),
                            )
                        }
                    }
                }
                recovered.set(true)
            }
        }
        read()
    }

    override suspend fun update(transform: (ScheduleState) -> ScheduleState): ScheduleState = withContext(io) {
        recoverIfNeeded()
        var next: ScheduleState? = null
        dataStore.edit { prefs ->
            val value = transform(read(prefs))
            write(prefs, value)
            next = value
        }
        next ?: read()
    }

    override suspend fun markAuthCorrupted(): ScheduleState = withContext(io) {
        var next: ScheduleState? = null
        dataStore.edit { prefs ->
            val value = read(prefs).copy(
                needsReimport = true,
                reimportPrompted = false,
                failStreak = 0,
                nextEligibleAt = null,
            )
            write(prefs, value)
            next = value
        }
        next ?: read()
    }

    private suspend fun read(): ScheduleState = read(dataStore.data.first())

    private fun read(prefs: Preferences): ScheduleState = ScheduleState(
        lastAttemptAt = prefs[KEY_LAST_ATTEMPT]?.let(Instant::parse),
        lastSuccessAt = prefs[KEY_LAST_SUCCESS]?.let(Instant::parse),
        failStreak = prefs[KEY_FAIL_STREAK]?.toInt() ?: 0,
        baseInterval = Duration.ofMinutes(prefs[KEY_BASE_INTERVAL_MIN] ?: Consts.DEFAULT_INTERVAL_MINUTES),
        nextEligibleAt = prefs[KEY_NEXT_ELIGIBLE]?.let(Instant::parse),
        needsReimport = prefs[KEY_NEEDS_REIMPORT] ?: false,
        reimportPrompted = prefs[KEY_REIMPORT_PROMPTED] ?: false,
        nextAlarmAt = prefs[KEY_NEXT_ALARM]?.let(Instant::parse),
        acknowledgedImportId = prefs[KEY_ACK_IMPORT_ID],
        quietHoursEnabled = prefs[KEY_QUIET_ENABLED] ?: true,
        notificationsEnabled = prefs[KEY_NOTIFY_ENABLED] ?: true,
        exactAlarmEnabled = prefs[KEY_EXACT_ENABLED] ?: false,
    )

    private fun write(prefs: androidx.datastore.preferences.core.MutablePreferences, state: ScheduleState) {
        prefs[KEY_LAST_ATTEMPT] = state.lastAttemptAt?.toString()
        prefs[KEY_LAST_SUCCESS] = state.lastSuccessAt?.toString()
        prefs[KEY_FAIL_STREAK] = state.failStreak.toLong()
        prefs[KEY_BASE_INTERVAL_MIN] = state.baseInterval.toMinutes()
        prefs[KEY_NEXT_ELIGIBLE] = state.nextEligibleAt?.toString()
        prefs[KEY_NEEDS_REIMPORT] = state.needsReimport
        prefs[KEY_REIMPORT_PROMPTED] = state.reimportPrompted
        prefs[KEY_NEXT_ALARM] = state.nextAlarmAt?.toString()
        prefs[KEY_ACK_IMPORT_ID] = state.acknowledgedImportId
        prefs[KEY_QUIET_ENABLED] = state.quietHoursEnabled
        prefs[KEY_NOTIFY_ENABLED] = state.notificationsEnabled
        prefs[KEY_EXACT_ENABLED] = state.exactAlarmEnabled
    }

    private companion object {
        val KEY_LAST_ATTEMPT = stringPreferencesKey("lastAttemptAt")
        val KEY_LAST_SUCCESS = stringPreferencesKey("lastSuccessAt")
        val KEY_FAIL_STREAK = longPreferencesKey("failStreak")
        val KEY_BASE_INTERVAL_MIN = longPreferencesKey("baseIntervalMinutes")
        val KEY_NEXT_ELIGIBLE = stringPreferencesKey("nextEligibleAt")
        val KEY_NEEDS_REIMPORT = booleanPreferencesKey("needsReimport")
        val KEY_REIMPORT_PROMPTED = booleanPreferencesKey("reimportPrompted")
        val KEY_NEXT_ALARM = stringPreferencesKey("nextAlarmAt")
        val KEY_ACK_IMPORT_ID = stringPreferencesKey("acknowledgedImportId")
        val KEY_QUIET_ENABLED = booleanPreferencesKey("quietHoursEnabled")
        val KEY_NOTIFY_ENABLED = booleanPreferencesKey("notificationsEnabled")
        val KEY_EXACT_ENABLED = booleanPreferencesKey("exactAlarmEnabled")
    }
}
```

字段读写清单与 `PLAN.md` §7.8 一一对应；`baseInterval` 落盘为单位「分钟」（允许 15/30/60 三档，读回时 `Duration.ofMinutes`），避免毫秒精度带来的无意义抖动。设置镜像三字段（`quietHoursEnabled` / `notificationsEnabled` / `exactAlarmEnabled`）与调度字段同文件，保持 `PLAN.md` §8 的「4 个 preferences_pb」布局不变。

启动恢复的挂载点（两处，语义相同、幂等）：

```kotlin
// TelecomFlowApp.onCreate()：进程启动即恢复，失败不影响启动
scope.launch { runCatching { graph.scheduleStore.recoverIfNeeded() } }

// ScheduleStateStore.load()：后台 alarm / Worker 不启动 Activity 时的权威兜底（N12）
```

### 3.6 SnapshotStore（first-of-day / 跨月 / 套餐变更 / 趋势，全文）

**`data/SnapshotStore.kt`**

```kotlin
package com.keke.telecomflow.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.model.DailySnapshot
import com.keke.telecomflow.data.serial.AppJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlin.math.abs

enum class ResetReason { CROSS_MONTH, PLAN_CHANGED }

sealed interface SnapshotUpdate {
    /** 当天已有快照 → 原样保留（first-of-day 不可变）。 */
    data object Unchanged : SnapshotUpdate

    data class Appended(val snapshots: List<DailySnapshot>) : SnapshotUpdate

    data class Reset(val snapshots: List<DailySnapshot>, val reason: ResetReason) : SnapshotUpdate
}

/** 快照规则的纯函数口径，单测直接打这里（9.1 的 SnapshotStoreTest）。 */
object SnapshotRules {

    fun update(buffer: List<DailySnapshot>, incoming: DailySnapshot): SnapshotUpdate {
        val last = buffer.lastOrNull()
        // 1) first-of-day：同一 date 只保留当天首次成功值，同日不覆盖
        if (last != null && last.date == incoming.date) return SnapshotUpdate.Unchanged
        // 2) 跨月（自然月）→ 清空缓冲
        if (last != null && YearMonth.from(last.date) != YearMonth.from(incoming.date)) {
            return SnapshotUpdate.Reset(listOf(incoming), ResetReason.CROSS_MONTH)
        }
        // 3) 套餐变更 → 清空缓冲，当天不出「连续消耗」提示
        if (last != null && planChanged(last, incoming)) {
            return SnapshotUpdate.Reset(listOf(incoming), ResetReason.PLAN_CHANGED)
        }
        // 4) 追加并裁剪到 31 条（按 date 升序丢最旧）
        val appended = buffer + incoming
        return SnapshotUpdate.Appended(appended.takeLast(Consts.SNAPSHOT_LIMIT))
    }

    /**
     * 套餐变更判定（P1 口径）：
     * ① commonBalanceKb 上升 > 1024 KB 且 commonUsedKb 未下降；或
     * ② 派生总量变化 > 5%（previousTotal ∈ {null, 0} 时跳过百分比判断，不除零）。
     */
    fun planChanged(previous: DailySnapshot, current: DailySnapshot): Boolean {
        val balanceJump = current.commonBalanceKb - previous.commonBalanceKb > Consts.PLAN_CHANGE_BALANCE_KB
        val usedNotDown = current.commonUsedKb >= previous.commonUsedKb
        if (balanceJump && usedNotDown) return true
        val previousTotal = previous.commonUsedKb + previous.commonBalanceKb
        if (previousTotal <= 0L) return false                       // 守卫：不除零
        val currentTotal = current.commonUsedKb + current.commonBalanceKb
        val ratio = abs(currentTotal - previousTotal).toDouble() / previousTotal.toDouble()
        return ratio > Consts.PLAN_CHANGE_RATIO
    }

    /** 趋势判定：需要 4 条快照 = 3 个连续有效日差，且 3 天都 > 1.5 × 判定时刻的日均可用。 */
    fun trendWarning(snapshots: List<DailySnapshot>, dailyAllowanceKb: Double?): TrendView {
        if (snapshots.size < Consts.TREND_REQUIRED_SNAPSHOTS) return TrendView(TrendLevel.INSUFFICIENT, emptyList())
        val window = snapshots.takeLast(Consts.TREND_REQUIRED_SNAPSHOTS)
        val days = mutableListOf<TrendDay>()
        for (index in 1 until window.size) {
            val previous = window[index - 1]
            val current = window[index]
            if (ChronoUnit.DAYS.between(previous.date, current.date) != 1L) {
                return TrendView(TrendLevel.INSUFFICIENT, emptyList())
            }
            val elapsed = Duration.between(previous.at, current.at)
            if (elapsed < Consts.SNAPSHOT_MIN_GAP || elapsed > Consts.SNAPSHOT_MAX_GAP) {
                return TrendView(TrendLevel.INSUFFICIENT, emptyList())
            }
            val deltaKb = current.commonUsedKb - previous.commonUsedKb
            if (deltaKb <= 0L) return TrendView(TrendLevel.INSUFFICIENT, emptyList())
            // 按采样间隔归一化到 24h
            val perDay = deltaKb.toDouble() * Consts.SECONDS_PER_DAY / elapsed.seconds.toDouble()
            days += TrendDay(current.date, perDay)
        }
        val allowance = dailyAllowanceKb ?: return TrendView(TrendLevel.UNKNOWN, days)
        val threshold = allowance * Consts.TREND_FACTOR
        val level = if (days.all { it.usedKbPerDay > threshold }) TrendLevel.HIGH else TrendLevel.NORMAL
        return TrendView(level, days)
    }
}

enum class TrendLevel { HIGH, NORMAL, UNKNOWN, INSUFFICIENT }

data class TrendDay(val date: LocalDate, val usedKbPerDay: Double)

data class TrendView(val level: TrendLevel, val days: List<TrendDay>)

/** 落盘：单 JSON 值，31 条上限，写入前过 SnapshotRules。 */
class SnapshotStore(
    private val dataStore: DataStore<Preferences>,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val serializer = ListSerializer(DailySnapshot.serializer())

    /** UI 只读流（趋势提示），不参与写入判定。 */
    val snapshots: Flow<List<DailySnapshot>> = dataStore.data.map { prefs ->
        prefs[KEY_SNAPSHOTS]?.let { raw ->
            runCatching { AppJson.decodeFromString(serializer, raw) }.getOrDefault(emptyList())
        } ?: emptyList()
    }

    suspend fun read(): List<DailySnapshot> = withContext(io) {
        val raw = dataStore.data.first()[KEY_SNAPSHOTS] ?: return@withContext emptyList()
        runCatching { AppJson.decodeFromString(serializer, raw) }.getOrDefault(emptyList())
    }

    suspend fun record(snapshot: DailySnapshot): SnapshotUpdate = withContext(io) {
        var applied: SnapshotUpdate = SnapshotUpdate.Unchanged
        dataStore.edit { prefs ->
            val buffer = prefs[KEY_SNAPSHOTS]?.let {
                runCatching { AppJson.decodeFromString(serializer, it) }.getOrDefault(emptyList())
            } ?: emptyList()
            val update = SnapshotRules.update(buffer, snapshot)
            applied = update
            val next = when (update) {
                SnapshotUpdate.Unchanged -> buffer
                is SnapshotUpdate.Appended -> update.snapshots
                is SnapshotUpdate.Reset -> update.snapshots
            }
            prefs[KEY_SNAPSHOTS] = AppJson.encodeToString(serializer, next)
        }
        applied
    }

    private companion object {
        val KEY_SNAPSHOTS = stringPreferencesKey("snapshots")
    }
}
```

写快照的前置条件（`PLAN.md` §8 快照写入规则 2）：`commonUsedKb` / `commonBalanceKb` / `totalAmountUsedKb` 任一为 null 时**不调用** `record()`——不用 0 代替，也不影响其它日期已写入的快照。跨月清空、套餐变更清空都由 `SnapshotRules.update` 完成，调用方不做二次判断。当天被判为 `Reset` 或 `Unchanged` 时，UI 一律不出趋势提示（`TrendLevel.INSUFFICIENT` 或当日 `Reset` 标记）。

### 3.7 RawCache（唯一开关 `RAW_CACHE_ENABLED`）

**`cache/RawCache.kt`**

```kotlin
package com.keke.telecomflow.cache

import android.content.Context
import com.keke.telecomflow.BuildConfig
import java.io.File

/**
 * 原始响应落盘：debug=true 写；releaseLike=false、release=false 都不写（N6）。
 * 不参与渲染，仅排障。
 */
class RawCache(private val context: Context) {

    fun writeIfEnabled(body: String) {
        if (!BuildConfig.RAW_CACHE_ENABLED) return
        runCatching { File(context.cacheDir, FILE_NAME).writeText(body) }
    }

    fun path(): File = File(context.cacheDir, FILE_NAME)

    private companion object {
        const val FILE_NAME = "last_raw.json"
    }
}
```

`releaseLike` 通过 `initWith(release)` 继承同一个 `RAW_CACHE_ENABLED=false`，只把 `debuggable` 打开——这是 N6 用 `run-as` 断言「文件不存在」的等价 release 证据。

### 3.8 FlowStore（全文）

**`data/FlowStore.kt`**

```kotlin
package com.keke.telecomflow.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.data.serial.AppJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** 展示数据：单 JSON 值整体读写；不含原始 JSON 与 token（N6）。 */
class FlowStore(
    private val dataStore: DataStore<Preferences>,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {

    val summary: Flow<FlowSummary?> = dataStore.data.map { prefs ->
        prefs[KEY_FLOW]?.let { raw ->
            runCatching { AppJson.decodeFromString(FlowSummary.serializer(), raw) }.getOrNull()
        }
    }

    suspend fun read(): FlowSummary? = withContext(io) { summary.first() }

    suspend fun write(value: FlowSummary) {
        withContext(io) {
            dataStore.edit { prefs ->
                prefs[KEY_FLOW] = AppJson.encodeToString(FlowSummary.serializer(), value)
            }
        }
    }

    private companion object {
        val KEY_FLOW = stringPreferencesKey("flow")
    }
}
```

写入顺序约束：`FlowStore.write()` 只能在 `ScheduleState.lastSuccessAt` 写完之后调用（`PLAN.md` §7.8），它写出的 `fetchedAt` 只是 UI 镜像，任何调度判定都不得读它。

---

## 4. 网络层

### 4.1 TelecomApi 与请求构造（全文）

**`net/RequestBuilder.kt`**

```kotlin
package com.keke.telecomflow.net

import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.core.shift
import com.keke.telecomflow.data.model.AuthCredential
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** 请求体只读 AuthCredential；本节不出现任何运行期硬编码常量（PLAN §5.1）。 */
object RequestBuilder {

    const val ENDPOINT: String = "https://appfuwu.189.cn:9021/query/qryImportantData"

    private val TIMESTAMP_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMddHHmm00")

    fun timestamp(now: Instant, zone: ZoneId = CN_ZONE): String =
        TIMESTAMP_FORMAT.format(ZonedDateTime.ofInstant(now, zone))

    fun body(credential: AuthCredential, now: Instant, zone: ZoneId = CN_ZONE): JsonObject {
        val account = shift(credential.phone, 2)
        return buildJsonObject {
            put(
                "content",
                buildJsonObject {
                    put(
                        "fieldData",
                        buildJsonObject {
                            put("provinceCode", credential.provinceCode)
                            put("cityCode", credential.cityCode)
                            put("shopId", credential.consts.shopId)
                            put("isChinatelecom", "0")
                            put("account", account)
                        },
                    )
                    put("attach", "test")
                },
            )
            put(
                "headerInfos",
                buildJsonObject {
                    put("code", "userFluxPackage")
                    put("clientType", credential.clientType)
                    put("timestamp", timestamp(now, zone))
                    put("shopId", credential.consts.shopId)
                    put("source", credential.consts.source)
                    put("sourcePassword", credential.consts.sourcePassword)
                    put("userLoginName", account)
                    put("token", credential.token)
                },
            )
        }
    }
}
```

**`net/TelecomApi.kt`**

```kotlin
package com.keke.telecomflow.net

import com.keke.telecomflow.data.model.AuthCredential
import com.keke.telecomflow.data.serial.AppJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit

interface TelecomApi {
    suspend fun query(credential: AuthCredential, now: Instant): ApiOutcome
}

class OkHttpTelecomApi(
    private val client: OkHttpClient = defaultClient(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : TelecomApi {

    override suspend fun query(credential: AuthCredential, now: Instant): ApiOutcome = withContext(io) {
        val payload = AppJson.encodeToString(
            JsonObject.serializer(),
            RequestBuilder.body(credential, now),
        )
        val request = Request.Builder()
            .url(RequestBuilder.ENDPOINT)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
            .header("user-agent", credential.userAgent)
            .build()
        try {
            client.newCall(request).execute().use { response ->
                ApiClassifier.classify(response.code, response.body?.string().orEmpty())
            }
        } catch (e: IOException) {
            ApiOutcome.HttpError(0, "网络异常：${e.javaClass.simpleName}")
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=UTF-8".toMediaType()

        /** 必须用域名访问（SNI），禁止 IP 直连、禁止放宽 hostnameVerifier（PLAN §4.1）。 */
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }
}
```

`user-agent` 取 `<AuthCredential.userAgent>`（导入时解析的最终值），不在运行期读常量表。`timestamp` 固定按 `Asia/Shanghai` 生成，与设备时区无关（`TimestampTest` 用固定 `Instant` + 非 CN 时区断言）。

### 4.2 响应分类（`ApiOutcome`）与错误码映射（全文）

**`net/ApiOutcome.kt`**

```kotlin
package com.keke.telecomflow.net

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

sealed interface ApiOutcome {
    /** resultCode == "0000"：payload 交 FlowParser 继续解析。 */
    data class Success(val payload: JsonObject) : ApiOutcome

    /** token 失效：不计数、不退避、`nextEligibleAt` 置 null、`needsReimport = true`。 */
    data object AuthX201 : ApiOutcome

    /** 服务端返回鉴权字段为空（防御路径）：按无 token 处理，但已出网。 */
    data object AuthX110 : ApiOutcome

    data class HttpError(val code: Int, val message: String) : ApiOutcome

    data class ParseError(val message: String) : ApiOutcome
}

object ApiClassifier {

    fun classify(httpCode: Int, body: String): ApiOutcome {
        if (httpCode !in 200..299) return ApiOutcome.HttpError(httpCode, "HTTP $httpCode")
        val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: return ApiOutcome.ParseError("响应不是 JSON 对象")
        when ((root["headerInfos"] as? JsonObject)?.stringOrNull("code")) {
            "X201" -> return ApiOutcome.AuthX201
            "X110" -> return ApiOutcome.AuthX110
        }
        val responseData = root["responseData"] as? JsonObject
            ?: return ApiOutcome.ParseError("缺少 responseData")
        val resultCode = responseData.stringOrNull("resultCode")
        if (resultCode != "0000") return ApiOutcome.ParseError("resultCode=$resultCode")
        return ApiOutcome.Success(root)
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
```

| 响应特征 | `ApiOutcome` | 调度后果（`PLAN.md` §7.4） |
|---|---|---|
| HTTP 2xx 且 `responseData.resultCode == "0000"` | `Success` | `onSuccess`：`lastSuccessAt=now`、`failStreak=0`、`nextEligibleAt=null`、`needsReimport=false` |
| `headerInfos.code == "X201"` | `AuthX201` | `needsReimport=true`、`nextEligibleAt=null`、`failStreak` 保持原值（不 +1）、`lastAttemptAt` 不回滚（本次已出网）、`reimportPrompted` 仅 false→true 一次 |
| `headerInfos.code == "X110"`（服务端防御路径） | `AuthX110` | 与 X201 同口径：已出网、`lastAttemptAt` 不回滚、`needsReimport=true`、`failStreak` 不 +1、`nextEligibleAt=null`、`reimportPrompted` 仅一次 |
| 其它 `resultCode`（非 `0000`） | `ParseError` | 按在线失败处理：`failStreak +1` + 退避（§5.5） |
| 非 2xx | `HttpError` | 同上（在线失败） |
| IOException / 超时 | `HttpError(0, …)` | 同上（Gate 已 Run，按在线失败计数，不复检网络） |

本地无 token 的 `X110` 语义与本表不同：那是 Gate **之前**就 `Skip(NEEDS_REIMPORT)`，不出网、`lastAttemptAt` 不变（N9 的 NEEDS_REIMPORT 分支；与 S17 的时钟回拨无关）。两条路径必须分开断言（9.1 的 `GateTest` 与 `CoordinatorTest`）。

### 4.3 响应 → 模型（`FlowParser` 全文）

**`data/FlowParser.kt`**

```kotlin
package com.keke.telecomflow.data

import com.keke.telecomflow.data.model.FlowItem
import com.keke.telecomflow.data.model.FlowSummary
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

/**
 * 宽松解析：任何未返回的节点落 null，禁止用 0 兜底（PLAN §5.3、N10）。
 * 只有 responseData / data 整体缺失才返回 null（视为解析失败）。
 */
object FlowParser {

    private val SIZE_REGEX = Regex("([0-9]+(?:\\.[0-9]+)?)\\s*(TB|GB|MB|KB|B)?", RegexOption.IGNORE_CASE)
    private val MINUTE_REGEX = Regex("([0-9]+)")

    fun parse(root: JsonObject, phone: String, fetchedAt: Instant): FlowSummary? {
        val responseData = root["responseData"] as? JsonObject ?: return null
        val data = responseData["data"] as? JsonObject ?: return null

        val flowInfo = data["flowInfo"] as? JsonObject
        val totalAmount = flowInfo?.obj("totalAmount")
        val commonFlow = flowInfo?.obj("commonFlow")
        val specialAmount = flowInfo?.obj("specialAmount")
        val voiceInfo = data.obj("voiceInfo")?.obj("voiceDataInfo")
        val balanceInfo = data.obj("balanceInfo")?.obj("indexBalanceDataInfo")

        val items = (flowInfo?.get("flowList") as? kotlinx.serialization.json.JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let(::toItem) }
            ?: emptyList()

        // PLAN v1.4：语音主口径 = voiceBars 里标题含「通用」的条目；合计值只做回退与保留
        val voiceRoot = data.obj("voiceInfo")
        val voiceBars = (voiceRoot?.get("voiceBars") as? kotlinx.serialization.json.JsonArray)
            ?.mapNotNull { it as? JsonObject } ?: emptyList()
        val generalBar = voiceBars.firstOrNull { it.str("title")?.contains("通用") == true }
        val dedicatedBar = voiceBars.firstOrNull { it.str("title")?.contains("专用") == true }
        val voiceGeneralBalanceMin = parseMinutes(generalBar?.str("rightTitleHh")) ?: voiceInfo?.int("balance")
        val voiceGeneralUsedMin = parseMinutes(generalBar?.str("leftTitleHh")) ?: voiceInfo?.int("used")
        val voiceDedicatedBalanceMin = parseMinutes(dedicatedBar?.str("rightTitleHh"))

        // PLAN v1.4：欠费 arrear 非空优先，空/缺回落 balance
        val plainBalance = balanceInfo?.str("balance")
        val arrearYuan = balanceInfo?.str("arrear")?.takeIf { it.isNotBlank() } ?: plainBalance

        return FlowSummary(
            phone = phone,
            balanceYuan = balanceInfo?.str("balance"),
            voiceUsedMin = voiceInfo?.int("used"),
            voiceTotalMin = voiceInfo?.int("total"),
            voiceBalanceMin = voiceInfo?.int("balance"),
            commonUsedKb = commonFlow?.long("used"),
            commonBalanceKb = commonFlow?.long("balance"),
            commonOverKb = commonFlow?.long("over"),
            totalAmountUsedKb = totalAmount?.long("used"),
            totalAmountBalanceKb = totalAmount?.long("balance"),
            totalAmountOverKb = totalAmount?.long("over"),
            specialUsedKb = specialAmount?.long("used"),
            specialBalanceKb = specialAmount?.long("balance"),
            smsLeft = data.obj("smsInfo")?.int("left"),
            arrearYuan = arrearYuan,
            voiceGeneralBalanceMin = voiceGeneralBalanceMin,
            voiceGeneralUsedMin = voiceGeneralUsedMin,
            voiceDedicatedBalanceMin = voiceDedicatedBalanceMin,
            items = items,
            fetchedAt = fetchedAt,
        )
    }

    /** flowList 四分支（PLAN §8）：①已用+剩余 ②已超出 ③达量降速/不限量 ④无数值。 */
    fun toItem(source: JsonObject): FlowItem? {
        val leftTitleHh = source.str("leftTitleHh")
        val rightTitleHh = source.str("rightTitleHh")
        val leftTitle = source.str("leftTitle").orEmpty()
        val rightTitle = source.str("rightTitle").orEmpty()
        val leftKb = parseSizeKb(leftTitleHh)
        val rightKb = parseSizeKb(rightTitleHh)
        val isOver = rightTitle.contains("超出") || leftTitle.contains("超出")

        val numbers: Triple<Long?, Long?, Long?> = when {
            isOver && leftKb != null -> Triple(leftKb, 0L, leftKb)          // ② 唯一允许的「规则推导零」
            leftKb != null && rightKb != null -> Triple(leftKb, rightKb, leftKb + rightKb)  // ①
            leftKb != null -> Triple(leftKb, null, null)                     // ③ 未知 ≠ 0
            else -> Triple(null, null, null)                                 // ④
        }
        if (leftTitleHh.isNullOrBlank() && rightTitleHh.isNullOrBlank() && leftTitle.isBlank()) return null

        return FlowItem(
            title = source.str("title").orEmpty(),
            leftTitle = leftTitle,
            leftTitleHh = leftTitleHh,
            rightTitle = rightTitle,
            rightTitleHh = rightTitleHh,
            rightTitleEnd = source.str("rightTitleEnd"),
            usedKb = numbers.first,
            balanceKb = numbers.second,
            totalKb = numbers.third,
        )
    }

    /** 分钟文案换算：`"6002分钟"` → 6002；空串/无数字 → null（不落 0）。 */
    fun parseMinutes(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        return MINUTE_REGEX.find(text)?.groupValues?.get(1)?.toIntOrNull()
    }

    /** 文案单位换算：KB/MB/GB/TB 大小写不敏感，1 MB = 1024 KB；无后缀按 KB。 */
    fun parseSizeKb(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        val match = SIZE_REGEX.find(text) ?: return null
        val number = match.groupValues[1].toDoubleOrNull() ?: return null
        val unit = match.groupValues[2].uppercase()
        val kb = when (unit) {
            "B" -> number / 1024.0
            "MB" -> number * 1024.0
            "GB" -> number * 1024.0 * 1024.0
            "TB" -> number * 1024.0 * 1024.0 * 1024.0
            else -> number
        }
        return kb.toLong()
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /**
     * 真实响应里 KB / 分钟数都是**字符串**（`"used":"7577570"`），空串 `""` 表示运营商没给值。
     * 因此接受「数字字面量」与「数字字符串」两种形态；空串/非数字/null 一律 null（N10：禁止 0 兜底）。
     */
    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }?.toIntOrNull()

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }?.toLongOrNull()

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
}
```

解析纪律：`flowList` 里无法归入 ①–④ 的条目整条跳过（`mapNotNull`），**不编造数值**；分支 ② 的 `0L` 是文档规则推导零，只在本分支出现，不得扩散到缺节点场景（N10）。`smsLeft` 只有接口真给了短信节点才有值（M0 用 fixture 确认，`PLAN.md` §3 的 V2）。

### 4.4 超时与重试纪律

| 项 | 取值 | 理由 |
|---|---|---|
| `connectTimeout` | 10 s | 移动网络建连上限 |
| `readTimeout` | 15 s | 接口返回体很小，15 s 足够 |
| `callTimeout` | 30 s | 与 `AlarmReceiver` 的 10 s 预算解耦：请求只在 Worker 里，不在 receiver 里 |
| `retryOnConnectionFailure` | `false` | 不让 OkHttp 自己重试，避免与项目退避叠加 |
| 失败重试 | **无**（不返回 `Result.retry()`） | 退避完全由 `nextEligibleAt` + `AlarmScheduler` 控制（§5.5） |
| 并发 | 单 unique work 链 | 同一时刻最多一个在途刷新（§5.6） |

`AlarmReceiver` 里**不做网络**，只有 `enqueue`；因此 HTTP 超时与 `goAsync` 的 10 秒预算互不影响。

### 4.5 回连补刷（`NetworkMonitor` 全文）

**`net/NetworkMonitor.kt`**

```kotlin
package com.keke.telecomflow.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import com.keke.telecomflow.worker.RefreshCoordinator
import com.keke.telecomflow.worker.Trigger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 回连事件 → `Trigger.CONNECTIVITY` 的唯一去重层（纯 Kotlin，可单测）。
 *
 * 系统在切网 / 回连 / Wi-Fi 与蜂窝互换时会连续回调多次；这里用「同一时刻只允许一个
 * CONNECTIVITY 请求在途」把抖动合并成一次。真正的节奏控制（静默期 / 退避 / 最小间隔 /
 * 30 秒防抖）仍由权威闸门负责——本类不读、不写任何调度状态。
 */
class ConnectivityDispatcher(
    private val scope: CoroutineScope,
    private val request: suspend (Trigger) -> Unit,
    private val onMerged: () -> Unit = {},
    private val onFailure: (Throwable) -> Unit = {},
) {

    private val inFlightInProgress = AtomicBoolean(false)

    /** 在途标志只用于合并抖动，不是闸门状态。 */
    val inFlight: Boolean get() = inFlightInProgress.get()

    fun onAvailable() {
        if (!inFlightInProgress.compareAndSet(false, true)) {
            onMerged()
            return
        }
        scope.launch {
            try {
                request(Trigger.CONNECTIVITY)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onFailure(e)          // 回连补刷失败不得拖垮进程；链路由 alarm / periodic 兜底
            } finally {
                inFlightInProgress.set(false)
            }
        }
    }
}

/**
 * 回连补刷（PLAN §7.3 / §7.9 / S14）：只在进程存活期间有效。
 *
 * 进程被杀后回调随进程消失——**明确不承诺**即时补刷，等下一次 alarm / periodic 到点（S14 的负向面）。
 * 注册失败只记日志，不影响 alarm 与 periodic 主链。
 */
class NetworkMonitor(
    private val context: Context,
    scope: CoroutineScope,
    coordinator: RefreshCoordinator,
) {

    private val dispatcher = ConnectivityDispatcher(
        scope = scope,
        request = { trigger -> coordinator.request(trigger) },
        onMerged = { Log.i(TAG, "回连抖动合并：上一次 CONNECTIVITY 请求仍在途") },
        onFailure = { e -> Log.w(TAG, "回连补刷入队失败", e) },
    )

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            dispatcher.onAvailable()
        }
    }

    /** 唯一注册点：`TelecomFlowApp.onCreate()`。重复调用会覆盖同一回调实例，不堆重复回调。 */
    fun start() {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { manager.registerDefaultNetworkCallback(callback) }
            .onFailure { Log.w(TAG, "注册 NetworkCallback 失败，回连补刷不可用", it) }
    }

    fun stop() {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { manager.unregisterNetworkCallback(callback) }
            .onFailure { Log.w(TAG, "注销 NetworkCallback 失败", it) }
    }

    private companion object {
        const val TAG = "NetworkMonitor"
    }
}
```

两层分开的理由：`ConnectivityDispatcher` 是纯 Kotlin 的去重层（系统一次切网会连续回调多次，这里合并成一次），
`NetworkMonitor` 只做 Android 粘合（注册/注销默认网络回调）。注册点唯一：`TelecomFlowApp.onCreate()`；
回连仍走同一闸门（静默期 / 退避 / 最小间隔 / 防抖照旧拦截），只把触发源记成 `CONNECTIVITY`。
失败一律 `onFailure` 上报 + `Log.w`，绝不因一次回连补刷失败拖垮进程（alarm / periodic 兜底）。

> S14 的负向面（进程死亡后无回调、等下一次 alarm）属生命周期断言，进程内无法用单测证明，
> 判据是「force-stop 后恢复网络，`netstats` 无新增出网，下一次出网发生在 `nextAlarmAt` 到点」。

## 5. 调度层

### 5.0 共享常量与时间工具（全文）

**`core/Consts.kt`**

```kotlin
package com.keke.telecomflow.core

import java.time.Duration

/** 全项目常量唯一出处；数值与 PLAN 附录口径一致（本文附录 B 是对照表）。 */
object Consts {

    // 周期
    const val DEFAULT_INTERVAL_MINUTES: Long = 15L
    val INTERVAL_OPTIONS_MINUTES: List<Long> = listOf(15L, 30L, 60L)

    // 闸门
    val DEBOUNCE: Duration = Duration.ofSeconds(30)
    val SCHEDULED_SKEW: Duration = Duration.ofSeconds(5)
    val MIN_ALARM_LEAD: Duration = Duration.ofSeconds(30)

    // 静默期（Asia/Shanghai 本地时间）
    const val QUIET_START_HOUR: Int = 0
    const val QUIET_END_HOUR: Int = 7

    // 快照与趋势
    const val SNAPSHOT_LIMIT: Int = 31
    val SNAPSHOT_MIN_GAP: Duration = Duration.ofHours(18)
    val SNAPSHOT_MAX_GAP: Duration = Duration.ofHours(30)
    const val TREND_REQUIRED_SNAPSHOTS: Int = 4
    const val TREND_FACTOR: Double = 1.5
    const val PLAN_CHANGE_BALANCE_KB: Long = 1024L
    const val PLAN_CHANGE_RATIO: Double = 0.05
    const val SECONDS_PER_DAY: Double = 86_400.0

    // 接收器预算与标识
    const val RECEIVER_BUDGET_MS: Long = 10_000L
    const val RESCHEDULE_BUDGET_MS: Long = 2_000L
    const val ALARM_REQUEST_CODE: Int = 1001
    const val NOTIFICATION_ID: Int = 1001
    const val UNIQUE_WORK_ONCE: String = "refresh-once"
    const val UNIQUE_WORK_PERIODIC: String = "refresh-periodic"

    // 体积门禁
    const val APK_LIMIT_BYTES: Long = 6L * 1024L * 1024L   // 6291456
}
```

**`core/TimeUtil.kt`**

```kotlin
package com.keke.telecomflow.core

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** 与 PLAN §5.1 同一时区：中国无夏令时，结论全年稳定。 */
val CN_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")

/** 手机号凯撒移位（PLAN §5.2）。 */
fun shift(value: String, delta: Int): String =
    value.map { ((it.code + delta) and 0xFFFF).toChar() }.joinToString("")

fun isQuietHours(now: Instant, enabled: Boolean = true, zone: ZoneId = CN_ZONE): Boolean {
    if (!enabled) return false
    val hour = ZonedDateTime.ofInstant(now, zone).hour
    return hour >= Consts.QUIET_START_HOUR && hour < Consts.QUIET_END_HOUR
}

/** 把一个落在静默期内的时刻移到下一个 07:00 边界。 */
fun nextQuietEnd(now: Instant, zone: ZoneId = CN_ZONE): Instant {
    val local = ZonedDateTime.ofInstant(now, zone)
    var end = local.toLocalDate().atTime(Consts.QUIET_END_HOUR, 0).atZone(zone)
    if (!end.isAfter(local)) end = end.plusDays(1)
    return end.toInstant()
}
```

**`core/AppClock.kt`**

```kotlin
package com.keke.telecomflow.core

import java.time.Instant

/** 可注入时钟：单测用固定时刻打闸门，真机用系统时钟。 */
interface AppClock {
    fun now(): Instant
}

object SystemAppClock : AppClock {
    override fun now(): Instant = Instant.now()
}
```

**`core/NetworkState.kt`**

```kotlin
package com.keke.telecomflow.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** 闸门输入快照：activeNetwork + NET_CAPABILITY_INTERNET（PLAN §7.4）。 */
class NetworkState(private val context: Context) {

    fun isOnline(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
```

### 5.1 闸门（`shouldRun` 全文）

**`worker/RefreshGate.kt`**

```kotlin
package com.keke.telecomflow.worker

import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.core.isQuietHours
import com.keke.telecomflow.data.model.ScheduleState
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

enum class Trigger { SCHEDULED, MANUAL, RESUME_UNLOCK, CONNECTIVITY, BOOT }

enum class Reason { NEEDS_REIMPORT, OFFLINE, DEBOUNCED, QUIET_HOURS, BACKOFF, TOO_SOON }

sealed interface Verdict {
    data object Run : Verdict
    data class Skip(val reason: Reason) : Verdict
}

/** 时钟回拨/早触发守卫：now 早于任一已记录时刻，时间类判据全部不可信。 */
fun clockRewound(now: Instant, state: ScheduleState): Boolean {
    val attemptRewound = state.lastAttemptAt?.let { now.isBefore(it) } == true
    val successRewound = state.lastSuccessAt?.let { now.isBefore(it) } == true
    return attemptRewound || successRewound
}

/**
 * 唯一判定点：alarm / Worker / receiver / 手动全部调这一个函数（PLAN §7.2）。
 * 顺序固定：token → 离线 → 防抖 → MANUAL 放行 → 静默期 → 退避 → 最小间隔。
 */
fun shouldRun(
    now: Instant,
    state: ScheduleState,
    trigger: Trigger,
    online: Boolean,
    hasToken: Boolean,
    zone: ZoneId = CN_ZONE,
): Verdict {
    if (state.needsReimport || !hasToken) return Verdict.Skip(Reason.NEEDS_REIMPORT)
    if (!online) return Verdict.Skip(Reason.OFFLINE)

    val rewound = clockRewound(now, state)

    // 30 秒防抖：所有触发源一致
    if (!rewound) {
        state.lastAttemptAt?.let { lastAttempt ->
            if (Duration.between(lastAttempt, now) < Consts.DEBOUNCE) return Verdict.Skip(Reason.DEBOUNCED)
        }
    }

    // MANUAL 只跳过静默期 / 退避 / 最小间隔
    if (trigger == Trigger.MANUAL) return Verdict.Run

    if (isQuietHours(now, state.quietHoursEnabled, zone)) return Verdict.Skip(Reason.QUIET_HOURS)

    if (!rewound) {
        // 失败退避：只由在线失败写入
        state.nextEligibleAt?.let { eligibleAt ->
            if (now.isBefore(eligibleAt)) return Verdict.Skip(Reason.BACKOFF)
        }
        // 正常最小间隔：lastSuccessAt + baseInterval，容忍 5 秒提前投递
        state.lastSuccessAt?.let { lastSuccess ->
            val threshold = lastSuccess.plus(state.baseInterval).minus(Consts.SCHEDULED_SKEW)
            if (now.isBefore(threshold)) return Verdict.Skip(Reason.TOO_SOON)
        }
    }

    return Verdict.Run
}
```

三条时间判据的分工（不得互相代用）：

| 判据 | 锚点 | 常量 | 何时不成立 |
|---|---|---|---|
| `DEBOUNCED` | `lastAttemptAt`（真正出网的时刻） | `DEBOUNCE = 30 s` | `lastAttemptAt == null`（首装）或时钟回拨 |
| `TOO_SOON` | `lastSuccessAt + baseInterval` | `SCHEDULED_SKEW = 5 s` 容忍早触发 | `lastSuccessAt == null`（首装） |
| `BACKOFF` | `nextEligibleAt`（只由在线失败写入） | 1× / 2× / 4× `baseInterval`（§5.5） | `nextEligibleAt == null` 或已过期 |

`clockRewound` 的落地语义：`now` 早于 `lastAttemptAt` 或 `lastSuccessAt` 时，`DEBOUNCED` / `BACKOFF` / `TOO_SOON` **三条全部跳过**（负的 `Duration` 会让 `Duration.between(...) < 30 s` 恒真、`now.isBefore(...)` 恒真，若不守卫就会把闸门永久锁死在 Skip，S17）。token 与离线两条不依赖时间，照常生效。

### 5.2 AlarmScheduler（唯一 alarm 出口，全文）

**`alarm/AlarmScheduler.kt`**

```kotlin
package com.keke.telecomflow.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import com.keke.telecomflow.core.AppClock
import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.core.isQuietHours
import com.keke.telecomflow.core.nextQuietEnd
import com.keke.telecomflow.data.ScheduleStateRepository
import com.keke.telecomflow.data.model.ScheduleState
import java.time.Instant
import java.time.ZoneId

/**
 * 候选时刻唯一口径（PLAN §7.2）：两个门槛（lastSuccessAt + baseInterval 与 nextEligibleAt）
 * 都存在时取更晚者，都不存在时兜底 now + baseInterval；静默期挪到下一 07:00 且不早于未来退避，
 * 末尾保证不早于 now + MIN_ALARM_LEAD。
 */
fun nextAlarmCandidate(now: Instant, state: ScheduleState, zone: ZoneId = CN_ZONE): Instant {
    val bySuccess = state.lastSuccessAt?.plus(state.baseInterval)
    val byBackoff = state.nextEligibleAt
    // 两个门槛都存在时取更晚者：effectiveInterval >= baseInterval，正常情况下 byBackoff 不会早于 bySuccess
    val earliest = listOfNotNull(bySuccess, byBackoff).filter { it.isAfter(now) }.maxOrNull()
        ?: now.plus(state.baseInterval)
    val quietAdjusted = if (state.quietHoursEnabled && isQuietHours(earliest, true, zone)) {
        nextQuietEnd(earliest, zone)
    } else {
        earliest
    }
    val notBeforeBackoff = if (byBackoff != null && byBackoff.isAfter(quietAdjusted)) byBackoff else quietAdjusted
    // 早触发 / 时钟回拨会让候选落在 now 附近；setAndAllowWhileIdle 对亚秒级重排会限流延后数分钟
    return maxOf(notBeforeBackoff, now.plus(Consts.MIN_ALARM_LEAD))
}

class AlarmScheduler(
    private val context: Context,
    private val store: ScheduleStateRepository,
    private val clock: AppClock,
) {

    /**
     * 所有 alarm 只从这里安排；用同一个 PendingIntent set*，系统自动覆盖旧 alarm，不会重复。
     * 精确通道仅在用户显式开启且系统授权可用时使用；否则一律回落 setAndAllowWhileIdle。
     */
    suspend fun schedule(now: Instant = clock.now()) {
        val state = store.load()
        val candidate = nextAlarmCandidate(now, state)
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val pendingIntent = alarmPendingIntent(context)

        if (state.exactAlarmEnabled && canScheduleExact(alarmManager)) {
            try {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    candidate.toEpochMilli(),
                    pendingIntent,
                )
            } catch (e: SecurityException) {
                Log.w(TAG, "精确闹钟授权被撤销，回落主通道", e)
                setInexact(alarmManager, candidate, pendingIntent)
            }
        } else {
            setInexact(alarmManager, candidate, pendingIntent)
        }

        store.update { it.copy(nextAlarmAt = candidate) }
    }

    suspend fun scheduleQuietly(now: Instant = clock.now()) {
        runCatching { schedule(now) }.onFailure { Log.w(TAG, "重排 alarm 失败", it) }
    }

    private fun setInexact(alarmManager: AlarmManager, candidate: Instant, pendingIntent: PendingIntent) {
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, candidate.toEpochMilli(), pendingIntent)
    }

    private fun canScheduleExact(alarmManager: AlarmManager): Boolean =
        runCatching { alarmManager.canScheduleExactAlarms() }.getOrDefault(false)

    companion object {
        const val ACTION_REFRESH_ALARM = "com.keke.telecomflow.action.REFRESH_ALARM"
        private const val TAG = "AlarmScheduler"

        /** 固定 requestCode + IMMUTABLE + UPDATE_CURRENT：set* 覆盖旧 alarm，不会堆出重复条目。 */
        fun alarmPendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context,
            Consts.ALARM_REQUEST_CODE,
            Intent(context, AlarmReceiver::class.java).setAction(ACTION_REFRESH_ALARM),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
```

候选由「`lastSuccessAt + baseInterval`」与「`nextEligibleAt`」两个门槛中较晚者决定，两者都不存在时才用 `now + baseInterval`；退避只会把间隔拉长（`effectiveInterval ≥ baseInterval`），因此正常态下候选就是 `lastSuccessAt + baseInterval`。

`MIN_ALARM_LEAD = 30 s` 的作用：当候选时刻已经过去或只差几毫秒时（例如刚写完 `lastSuccessAt` 就重排），保证不会把 alarm 设在「过去」，也避免系统立刻回调形成忙循环。`nextAlarmAt` 允许被提前或延后（改间隔、退避、静默期边界都会动它），不要求单调（`PLAN.md` §7.2 第 6 条）。

### 5.3 AlarmReceiver / BootReceiver / ManualRefreshReceiver / ExactAlarmPermissionReceiver（全文）

**`alarm/ReceiverJobs.kt`**

```kotlin
package com.keke.telecomflow.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.util.Log
import com.keke.telecomflow.AppGraph
import com.keke.telecomflow.TelecomFlowApp
import com.keke.telecomflow.core.Consts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "ReceiverJobs"

/**
 * receiver 的统一执行骨架（F2/F3）：
 * - 命中 `AppGraph.scope`，不再每次 onReceive 新建 CoroutineScope；
 * - `applicationContext as? TelecomFlowApp` 失败时立刻 `pending.finish()` 返回；
 * - 业务异常只记日志，`CancellationException` 继续上抛（不吞取消）；
 * - `pending.finish()` 在 finally 里**无条件**执行。
 */
internal fun BroadcastReceiver.runInGraph(
    context: Context,
    block: suspend (AppGraph) -> Unit,
) {
    val pending = goAsync()
    val app = context.applicationContext as? TelecomFlowApp
    if (app == null) {
        Log.e(TAG, "applicationContext 不是 TelecomFlowApp，放弃本次 ${this::class.simpleName}")
        pending.finish()
        return
    }
    app.graph.scope.launch {
        try {
            block(app.graph)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "${this@runInGraph::class.simpleName} 任务失败", e)
        } finally {
            pending.finish()
        }
    }
}

/**
 * 重排 alarm（F2）：预算超时**不静默**——先 Log.e，再用无预算路径兜底 set 一次，
 * 保证 alarm 链不会因为一次超时被掐断。
 */
internal suspend fun AppGraph.rescheduleAlarmWithBudget() {
    val withinBudget = withTimeoutOrNull(Consts.RESCHEDULE_BUDGET_MS) { alarmScheduler.scheduleQuietly() }
    if (withinBudget == null) {
        Log.e(TAG, "alarm 重排超出 ${Consts.RESCHEDULE_BUDGET_MS}ms 预算，走无预算兜底")
        alarmScheduler.scheduleQuietly()
    }
}
```

**`alarm/AlarmReceiver.kt`**

```kotlin
package com.keke.telecomflow.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.worker.Trigger
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 主通道：alarm 到点 → 过闸门 + 入队 + **无条件重排**（PLAN §7.2）。
 *
 * 只入队、不直接出网；闸门与落盘顺序由 `RefreshCoordinator` 统一负责（F1）。
 * 重排在 `finally` 里执行，且超出预算走无预算兜底（F2）。
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        runInGraph(context) { graph ->
            try {
                withTimeoutOrNull(Consts.RECEIVER_BUDGET_MS) {
                    graph.refreshCoordinator.request(Trigger.SCHEDULED)
                }
            } finally {
                graph.rescheduleAlarmWithBudget()
            }
        }
    }
}
```

**`alarm/BootReceiver.kt`**

```kotlin
package com.keke.telecomflow.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.worker.Trigger
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 开机 / 应用被替换后重建调度链（PLAN §7.2）：
 * `load()` 幂等恢复 → 重建 alarm → 入队一次 BOOT 刷新，收尾无条件重排（F2）。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        runInGraph(context) { graph ->
            try {
                withTimeoutOrNull(Consts.RECEIVER_BUDGET_MS) {
                    graph.scheduleStore.load()
                    graph.refreshCoordinator.request(Trigger.BOOT)
                }
            } finally {
                graph.rescheduleAlarmWithBudget()
            }
        }
    }

    companion object {
        private val ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
        )
    }
}
```

**`alarm/ManualRefreshReceiver.kt`**

```kotlin
package com.keke.telecomflow.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.worker.Trigger
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 通知「刷新」action 与小组件刷新键的入口（MANUAL）：不启动 App，只入队一次刷新。
 * MANUAL 的闸门例外（过静默期/最小间隔/退避，仍受 30 秒防抖）由 Coordinator 判定。
 * 手动刷新不重排既有 alarm（PLAN §7.2 第 5 条：不许把定时器越推越远）。
 */
class ManualRefreshReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        runInGraph(context) { graph ->
            withTimeoutOrNull(Consts.RECEIVER_BUDGET_MS) {
                graph.refreshCoordinator.request(Trigger.MANUAL)
            }
        }
    }

    companion object {
        const val ACTION_MANUAL_REFRESH = "com.keke.telecomflow.action.MANUAL_REFRESH"
    }
}
```

**`alarm/ExactAlarmPermissionReceiver.kt`**

```kotlin
package com.keke.telecomflow.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.keke.telecomflow.core.Consts
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 精确闹钟授权变化（授予或撤销）→ 同步开关并立即重排（PLAN §7.7）。
 * 未授权时 `AlarmScheduler` 自动回落 `setAndAllowWhileIdle`。
 */
class ExactAlarmPermissionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        runInGraph(context) { graph ->
            val exact = runCatching { graph.alarmScheduler.canScheduleExactNow() }.getOrDefault(false)
            withTimeoutOrNull(Consts.RESCHEDULE_BUDGET_MS) {
                graph.scheduleStore.update { it.copy(exactAlarmEnabled = exact) }
            }
            graph.rescheduleAlarmWithBudget()
        }
    }

    companion object {
        const val ACTION_EXACT_ALARM_CHANGED =
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
    }
}
```

### 5.4 RefreshWorker 与权威闸门（全文）

**`worker/RefreshCoordinator.kt`**

```kotlin
package com.keke.telecomflow.worker

import android.util.Log
import com.keke.telecomflow.core.AppClock
import com.keke.telecomflow.data.CredentialRepository
import com.keke.telecomflow.data.FlowParser
import com.keke.telecomflow.data.ScheduleStateRepository
import com.keke.telecomflow.data.model.AuthCredential
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.data.model.ScheduleState
import com.keke.telecomflow.net.ApiOutcome
import com.keke.telecomflow.net.TelecomApi
import com.keke.telecomflow.notify.RefreshNotifier
import java.time.Instant

sealed interface RunReport {
    data object Success : RunReport
    data class Skipped(val reason: Reason) : RunReport
    data class Failed(val message: String) : RunReport
}

/**
 * 闸门唯一调用点 + 唯一出网点（F1 收口）。
 *
 * 写序（不可调换，PLAN §7.2 / §7.4 / §7.8）：
 * 1. 权威判定用**最新**凭据与状态，不沿用入队时的初判（S15）；
 * 2. `Verdict.Skip` 一律不写 `lastAttemptAt` / `lastSuccessAt` / `nextEligibleAt`
 *    （`NEEDS_REIMPORT` 例外：立即落 `needsReimport`，这是 PLAN §7.2 点名的落盘）；
 * 3. `Verdict.Run` → 同一个 `edit` 写 `lastAttemptAt = now` → 随后**直接 POST**，中间不再过闸；
 * 4. 成功 → 先写 `ScheduleState.lastSuccessAt`（调度真源）→ 再写 `FlowSummary.fetchedAt`（UI 镜像）；
 * 5. `X201` / `X110` → 不计数（`failStreak` 保持原值）、`nextEligibleAt` 置 null 退出退避、
 *    `reimportPrompted` 只在 false→true 时提示一次；处理 X201 本身不再推进 `lastAttemptAt`。
 *
 * 出网后的副作用（重排 alarm / 通知）用参数注入，单测可直接断言调用顺序。
 */
class RefreshCoordinator(
    private val credentials: CredentialRepository,
    private val scheduleStore: ScheduleStateRepository,
    private val api: TelecomApi,
    private val enqueuer: RefreshEnqueuer,
    private val notifier: RefreshNotifier,
    private val writeSummary: suspend (FlowSummary) -> Unit,
    private val rescheduleAlarm: suspend () -> Unit,
    private val online: () -> Boolean,
    private val clock: AppClock,
) {

    /** 触发源入口：只做初判 + 入队（快速拒绝），权威判定在 [runOnce]。 */
    suspend fun request(trigger: Trigger) {
        val state = scheduleStore.load()
        val credential = credentials.read()
        val verdict = shouldRun(clock.now(), state, trigger, online(), credential != null)
        if (verdict is Verdict.Skip) {
            markReimportIfNeeded(verdict.reason, state)
            return
        }
        enqueuer.enqueueOnce(trigger)
    }

    /** 唯一出网点：Worker / 手动路径都走这里；入参 trigger 来自 Worker inputData。 */
    suspend fun runOnce(trigger: Trigger): RunReport {
        val now = clock.now()
        val credential = credentials.read()
        val state = scheduleStore.load()
        val verdict = shouldRun(now, state, trigger, online(), credential != null)

        if (verdict is Verdict.Skip) {
            markReimportIfNeeded(verdict.reason, state)
            return RunReport.Skipped(verdict.reason)
        }

        val cred = credential ?: return RunReport.Skipped(Reason.NEEDS_REIMPORT)

        // 写序 ①：Run → 同一个 edit 写 lastAttemptAt；写完直接 POST，中间不再过闸（否则被自己的防抖锁死）
        scheduleStore.update { it.copy(lastAttemptAt = now) }

        val report: RunReport = when (val outcome = api.query(cred, now)) {
            is ApiOutcome.Success -> handleSuccess(cred, outcome, now)
            ApiOutcome.AuthX201, ApiOutcome.AuthX110 -> {
                handleAuthInvalid()
                RunReport.Failed("token 失效，需要重新导入")
            }
            is ApiOutcome.HttpError -> handleFailure(now, outcome.message)
            is ApiOutcome.ParseError -> handleFailure(now, outcome.message)
        }

        rescheduleAlarm()   // 成功或失败都先落 ScheduleState，再重算 alarm
        return report
    }

    private suspend fun handleSuccess(
        credential: AuthCredential,
        outcome: ApiOutcome.Success,
        now: Instant,
    ): RunReport {
        val summary = FlowParser.parse(outcome.payload, credential.phone, now)
            ?: return handleFailure(now, "响应结构不完整（缺 responseData.data）")

        // 写序 ②：先 lastSuccessAt（调度真源），后 FlowSummary.fetchedAt（UI 镜像）；禁止反向
        scheduleStore.update { onSuccess(now, it) }
        writeSummary(summary)

        notifier.update(
            summary = summary,
            enabled = scheduleStore.load().notificationsEnabled,
            now = clock.now(),
        )
        return RunReport.Success
    }

    /**
     * X201 / 服务端 X110：本次已合法出网（`lastAttemptAt` 保持 Gate 写入值，不回滚），
     * 但处理本身不再推进它；不计数、不退避、退出已有退避窗口，重导入入口只提示一次。
     */
    private suspend fun handleAuthInvalid() {
        scheduleStore.update { it.copy(needsReimport = true, nextEligibleAt = null) }

        val current = scheduleStore.load()
        if (!current.reimportPrompted) {
            if (current.notificationsEnabled) {
                notifier.showReimportEntry()   // 通知关 / 权限被拒 → 首页横幅降级（PLAN §7.6）
            }
            // 去重真源：展示之后才置位，避免「展示了但没置位」重复提示
            scheduleStore.update { it.copy(reimportPrompted = true) }
        }
    }

    private suspend fun handleFailure(now: Instant, message: String): RunReport {
        Log.w(TAG, "在线失败：$message")
        scheduleStore.update { onOnlineFailure(now, it) }
        return RunReport.Failed(message)   // 保留上次 FlowSummary，不覆盖
    }

    /** 只有「判定到无 token」时立即落盘 needsReimport；其余 Skip 零写。 */
    private suspend fun markReimportIfNeeded(reason: Reason, state: ScheduleState) {
        if (reason == Reason.NEEDS_REIMPORT && !state.needsReimport) {
            scheduleStore.update { it.copy(needsReimport = true) }
        }
    }

    private companion object {
        const val TAG = "RefreshCoordinator"
    }
}
```

**`worker/RefreshWorker.kt`**

```kotlin
package com.keke.telecomflow.worker

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.keke.telecomflow.TelecomFlowApp
import kotlinx.coroutines.CancellationException

/** Worker inputData 的 trigger 解码唯一出处（未知/缺失按 `SCHEDULED`，不猜其它语义）。 */
fun triggerFromInput(name: String?): Trigger =
    Trigger.entries.firstOrNull { it.name == name } ?: Trigger.SCHEDULED

/**
 * 薄壳：只读 input trigger，全部逻辑交 [RefreshCoordinator]。
 *
 * 一律 `Result.success()`，不返回 `Result.retry()`——否则系统退避会与本项目 `nextEligibleAt`
 * 叠加成双退避（PLAN §7.2）。`finally` 里再排一次 alarm 是链不断的最后一道保险（N9），
 * 与 Coordinator 正常路径的 `rescheduleAlarm()` 用同一 PendingIntent 覆盖，不产生重复条目。
 */
class RefreshWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? TelecomFlowApp
        if (app == null) {
            Log.e(TAG, "applicationContext 不是 TelecomFlowApp，跳过本次刷新")
            return Result.success()
        }
        val trigger = triggerFromInput(inputData.getString(KEY_TRIGGER))
        try {
            app.graph.refreshCoordinator.runOnce(trigger)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "刷新异常，退避由 nextEligibleAt 接管", e)
        } finally {
            app.graph.alarmScheduler.scheduleQuietly()
        }
        return Result.success()
    }

    companion object {
        const val KEY_TRIGGER = "trigger"
        private const val TAG = "RefreshWorker"
    }
}
```

> M2 实际装配与早期草案的差异（本文件为准）：`SnapshotStore` / `RawCache` / `WidgetUpdater` 属 M3/M4，
> 尚未落地，`RefreshCoordinator` 因此**不持有**它们；UI 镜像写入与 alarm 重排用构造参数注入
> （`writeSummary` / `rescheduleAlarm`），通知走 `RefreshNotifier` 接口——这样单测能在 JVM 上
> 断言写序而不依赖 Android 运行时。
>
> **尚未落地的 M2 尾巴（不要当成已实现）**：① `net/NetworkMonitor` 与 `Trigger.CONNECTIVITY`
> 回连补刷（§4.5 / §7.9）——进程内回调未接，S14 的「进程死亡后无回调」因此暂无对照；
> ② 小组件与计算层（M3/M4）；③ `OngoingNotifier` 的真机通知可见性只在有成功刷新后才会出现。

顺序与不变量（不可调换）：

| 步骤 | 动作 | 违反后果 |
|---|---|---|
| 1 | 读最新 `AuthCredential` + `ScheduleState` | 沿用 enqueue 初判会漏掉排队期间的变化（S15） |
| 2 | 用 input trigger 调 `shouldRun` | 权威判定缺失 → 双触发/双退避 |
| 3 | `Skip` → `Result.success()`，不写 `lastAttemptAt` | 写了就破坏 N9 |
| 4 | `Run` → 原子写 `lastAttemptAt`，随后**直接 POST** | 中间再过闸会被自己的防抖锁死 |
| 5 | 响应 → 先写 `lastSuccessAt`/退避字段，再写 `FlowSummary` | 反序会让 UI 比调度真源更新 |
| 6 | `RefreshCoordinator` 正常路径与 `RefreshWorker` 的 `finally` 都会 `AlarmScheduler.schedule()`；同一路径最多两次、候选相同（`set*` 覆盖，不产生重复条目） | 断链（N9） |
| 7 | 通知 + 小组件 `updateAll()` | 展示层陈旧 |

`WorkEnqueuer` 刻意**不加** `NetworkType.CONNECTED` 约束：加了约束，离线时 Worker 会被系统挂起而不是走 `Skip(OFFLINE)`，N3 就无法在真机观察。

### 5.5 失败退避（全文）

**`worker/Backoff.kt`**

```kotlin
package com.keke.telecomflow.worker

import com.keke.telecomflow.data.model.ScheduleState
import java.time.Duration
import java.time.Instant

/** 唯一退避口径：第 1 次 1×、第 2 次 2×、第 3 次及以后 4×（上限 4×）。 */
fun effectiveInterval(base: Duration, failStreak: Int): Duration = when {
    failStreak <= 1 -> base
    failStreak == 2 -> base.multipliedBy(2)
    else -> base.multipliedBy(4)
}

/** 在线失败：只加计数与退避窗口，不动 lastSuccessAt / lastAttemptAt。 */
fun onOnlineFailure(now: Instant, state: ScheduleState): ScheduleState {
    val streak = state.failStreak + 1
    val interval = effectiveInterval(state.baseInterval, streak)
    return state.copy(failStreak = streak, nextEligibleAt = now.plus(interval))
}

/** 成功：清零计数、清空退避、复位重导入提示去重位。 */
fun onSuccess(now: Instant, state: ScheduleState): ScheduleState =
    state.copy(
        lastSuccessAt = now,
        failStreak = 0,
        nextEligibleAt = null,
        needsReimport = false,
        reimportPrompted = false,
    )
```

| `failStreak`（本次递增后） | `effectiveInterval` | 15 分钟基准下的下次窗口 |
|---|---|---|
| 1 | 1× | 15 分钟 |
| 2 | 2× | 30 分钟 |
| ≥ 3 | 4×（上限） | 60 分钟 |

`X201` / 服务端 `X110` **不进入**本表：它们固定 `nextEligibleAt = null`、`failStreak` 保持原值（`PLAN.md` §7.4）。`Result.retry()` 一律不返回，避免系统退避与本项目退避叠加成双退避。

### 5.6 unique work 名与策略

**`worker/RefreshEnqueuer.kt`**

```kotlin
package com.keke.telecomflow.worker

import java.time.Duration

/**
 * 出队口（Coordinator 与 WorkEnqueuer 之间唯一的缝）：
 * 单测用 fake 断言「Skip 不入队 / Run 入队一次」，实现类见 [WorkEnqueuer]。
 */
interface RefreshEnqueuer {

    fun enqueueOnce(trigger: Trigger)

    fun ensurePeriodic(interval: Duration)
}
```

**`worker/WorkEnqueuer.kt`**

```kotlin
package com.keke.telecomflow.worker

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.keke.telecomflow.core.Consts
import java.time.Duration

/** WorkManager 周期任务硬下限（官方 15 分钟）；间隔低于它一律按它排，不做 0 兜底。 */
val MIN_PERIODIC_INTERVAL: Duration = Duration.ofMinutes(15)

/**
 * 一次性刷新入队口（唯一策略定义）：`MANUAL` 用 `APPEND_OR_REPLACE` 排队，
 * 其余来源用 `KEEP` 与在途任务合并（PLAN §7.2 表）。
 */
fun oncePolicy(trigger: Trigger): ExistingWorkPolicy =
    if (trigger == Trigger.MANUAL) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP

/** 周期恢复入口的间隔归一：只抬高到硬下限，不改用户选定值。 */
fun periodicInterval(interval: Duration): Duration =
    if (interval < MIN_PERIODIC_INTERVAL) MIN_PERIODIC_INTERVAL else interval

/**
 * unique work 名与策略的唯一出队实现。两份 unique 名来自 `Consts`：
 * `refresh-once`（全部一次性刷新共用一条链）与 `refresh-periodic`（自恢复）。
 */
class WorkEnqueuer(private val context: Context) : RefreshEnqueuer {

    private val workManager: WorkManager get() = WorkManager.getInstance(context)

    override fun enqueueOnce(trigger: Trigger) {
        val request = OneTimeWorkRequestBuilder<RefreshWorker>()
            .setInputData(workDataOf(RefreshWorker.KEY_TRIGGER to trigger.name))
            .build()
        workManager.enqueueUniqueWork(Consts.UNIQUE_WORK_ONCE, oncePolicy(trigger), request)
    }

    /** 周期恢复：`UPDATE` 重排既有链，不重建（改间隔时也不丢任务）。 */
    override fun ensurePeriodic(interval: Duration) {
        val request = PeriodicWorkRequestBuilder<RefreshWorker>(periodicInterval(interval))
            .setInputData(workDataOf(RefreshWorker.KEY_TRIGGER to Trigger.SCHEDULED.name))
            .build()
        workManager.enqueueUniquePeriodicWork(
            Consts.UNIQUE_WORK_PERIODIC,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }
}
```

| 触发源 | 入口 | unique work | 策略 |
|---|---|---|---|
| alarm | `AlarmReceiver`（`goAsync`） | `refresh-once` | `KEEP` |
| periodic | WorkManager 周期任务 | `refresh-once` | `KEEP` |
| BOOT | `BootReceiver` | `refresh-once` | `KEEP` |
| CONNECTIVITY | `NetworkMonitor.registerDefaultNetworkCallback`（仅进程存活） | `refresh-once` | `KEEP` |
| RESUME_UNLOCK | `MainActivity.onCreate` 补刷（不重排 alarm） | `refresh-once` | `KEEP` |
| MANUAL（下拉 / 按钮 / 组件键 / 通知 action） | `ManualRefreshReceiver` / UI | `refresh-once` | `APPEND_OR_REPLACE` |
| periodic 间隔变更 | `WorkEnqueuer.ensurePeriodic` | `refresh-periodic` | `UPDATE` |

`MANUAL` 合并语义（`PLAN.md` §7.2，刻意取舍）：在途任务保留自己的 `trigger`；追加任务按自身 `MANUAL` 过闸，距 `lastAttemptAt` < 30 秒 → `Skip(DEBOUNCED)` 并展示刚完成的缓存，**不补发**；≥ 30 秒 → `Run` 且恰好多 1 次 POST。两种情况都以 `lastAttemptAt` 与请求计数为证。

---

## 6. 展示层

### 6.1 应用入口、容器与 MainActivity（全文）

**`TelecomFlowApp.kt`**

```kotlin
package com.keke.telecomflow

import android.app.Application
import android.util.Log
import kotlinx.coroutines.launch

/**
 * 应用进程入口：只装配 `AppGraph`，主线程不做 I/O。
 *
 * 进程启动后由后台协程完成两件事（不依赖 Activity 是否可见）：
 * 1. 调度状态幂等恢复（N12）；
 * 2. 按当前 `baseInterval` 用 `UPDATE` 重排 periodic 自恢复链（改间隔后不丢任务）。
 */
class TelecomFlowApp : Application() {

    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)

        graph.scope.launch {
            try {
                graph.scheduleStore.recoverIfNeeded()
            } catch (e: Exception) {
                Log.w(TAG, "启动恢复失败（下次 load() 会再试）", e)
            }
        }
        graph.scope.launch {
            try {
                graph.workEnqueuer.ensurePeriodic(graph.scheduleStore.load().baseInterval)
            } catch (e: Exception) {
                Log.w(TAG, "periodic 重排失败", e)
            }
        }
    }

    private companion object {
        const val TAG = "TelecomFlowApp"
    }
}
```

**`AppGraph.kt`**

```kotlin
package com.keke.telecomflow

import android.content.Context
import android.util.Log
import com.keke.telecomflow.alarm.AlarmScheduler
import com.keke.telecomflow.core.AppClock
import com.keke.telecomflow.core.NetworkState
import com.keke.telecomflow.core.SystemAppClock
import com.keke.telecomflow.data.AuthStore
import com.keke.telecomflow.data.FlowStore
import com.keke.telecomflow.data.ScheduleStateStore
import com.keke.telecomflow.data.authDataStore
import com.keke.telecomflow.data.flowDataStore
import com.keke.telecomflow.data.scheduleDataStore
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.net.OkHttpTelecomApi
import com.keke.telecomflow.net.TelecomApi
import com.keke.telecomflow.notify.OngoingNotifier
import com.keke.telecomflow.notify.RefreshNotifier
import com.keke.telecomflow.worker.RefreshCoordinator
import com.keke.telecomflow.worker.WorkEnqueuer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import java.time.Duration

/**
 * 手写容器：全部单例在这里装配，无 DI 框架（体积与可读性优先）。
 *
 * M2 起出网只有一个入口：[refreshCoordinator]（`request` 初判入队 / `runOnce` 权威出网）。
 * receiver、Worker、UI 手动刷新都只碰它，禁止再出现「receiver 直连 api」的路径（F1）。
 * 计算层（SnapshotStore / 日均与预测）与小组件（WidgetUpdater）属 M3/M4，落地后在这里补装配。
 */
class AppGraph(context: Context) {

    private val appContext: Context = context.applicationContext

    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val clock: AppClock = SystemAppClock
    val networkState: NetworkState = NetworkState(appContext)
    val flowStore: FlowStore = FlowStore(appContext.flowDataStore)
    val api: TelecomApi = OkHttpTelecomApi()
    val notifier: RefreshNotifier = OngoingNotifier(appContext)
    val workEnqueuer: WorkEnqueuer = WorkEnqueuer(appContext)

    val authStore: AuthStore by lazy {
        AuthStore(
            appContext.authDataStore,
            onCorrupted = {
                Log.w("AppGraph", "凭据损坏已清除，标记 needsReimport")
                scheduleStore.markAuthCorrupted()
            },
        )
    }

    /** 调度状态：M2 起由闸门/调度链共享；`load()` 内部即完成幂等启动恢复（N12）。 */
    val scheduleStore: ScheduleStateStore by lazy {
        ScheduleStateStore(
            dataStore = appContext.scheduleDataStore,
            credentialImportId = { authStore.read()?.importId },
        )
    }

    /** 唯一 alarm 出口（§5.2）：receiver / Worker / 设置页改间隔都只走它。 */
    val alarmScheduler: AlarmScheduler by lazy { AlarmScheduler(appContext, scheduleStore, clock) }

    /** 唯一出网点（§5.4）：闸门 + 三条写序都在它内部。 */
    val refreshCoordinator: RefreshCoordinator by lazy {
        RefreshCoordinator(
            credentials = authStore,
            scheduleStore = scheduleStore,
            api = api,
            enqueuer = workEnqueuer,
            notifier = notifier,
            writeSummary = { summary: FlowSummary -> flowStore.write(summary) },
            rescheduleAlarm = { alarmScheduler.scheduleQuietly() },
            online = { networkState.isOnline() },
            clock = clock,
        )
    }

    val flowSummary: Flow<FlowSummary?> get() = flowStore.summary

    /** 设置页写点（§6.4）：先落 `ScheduleState`，再 `UPDATE` periodic，最后统一重算 alarm。 */
    suspend fun applyInterval(interval: Duration) {
        scheduleStore.update { it.copy(baseInterval = interval) }
        workEnqueuer.ensurePeriodic(interval)
        alarmScheduler.scheduleQuietly()
    }

    suspend fun setQuietHours(enabled: Boolean) {
        scheduleStore.update { it.copy(quietHoursEnabled = enabled) }
        alarmScheduler.scheduleQuietly()
    }

    /** 通知开关只影响展示层：关 → 立即 cancel 且不重建；调度与 alarm 不受影响（N2）。 */
    suspend fun setNotifications(enabled: Boolean) {
        scheduleStore.update { it.copy(notificationsEnabled = enabled) }
        if (!enabled) notifier.cancel()
    }

    suspend fun setExactAlarm(enabled: Boolean) {
        scheduleStore.update { it.copy(exactAlarmEnabled = enabled) }
        alarmScheduler.scheduleQuietly()
    }
}
```

**`MainActivity.kt`**

```kotlin
package com.keke.telecomflow

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.keke.telecomflow.ui.AppRoot
import com.keke.telecomflow.ui.TelecomFlowTheme
import com.keke.telecomflow.worker.Trigger
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val graph: AppGraph by lazy { (application as TelecomFlowApp).graph }

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            // 拒绝 → 按「关」降级：cancel 常驻通知、App 内提示；不重复弹窗（PLAN §7.6）
            graph.notifier.onPermissionDenied()
        } else {
            graph.scope.launch { graph.setNotifications(true) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            TelecomFlowTheme {
                AppRoot(
                    graph = graph,
                    onRequestNotificationPermission = ::requestNotificationPermission,
                    onRequestExactAlarm = ::requestExactAlarm,
                    onRequestBatteryWhitelist = ::requestBatteryWhitelist,
                )
            }
        }
        // 冷启动 / 回前台只补刷，不重排既有 alarm（PLAN §7.2 第 5 条）
        graph.scope.launch {
            try {
                graph.refreshCoordinator.request(Trigger.RESUME_UNLOCK)
            } catch (e: Exception) {
                Log.w(TAG, "前台补刷入队失败", e)
            }
        }
    }

    /** 只允许前台 Activity 申请；后台 Worker 只检测授权状态并降级（PLAN §7.6）。 */
    fun requestNotificationPermission() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /** 精确刷新开关：只跳系统授权页，不静默申请（PLAN §7.7）。 */
    fun requestExactAlarm() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    Uri.parse("package:$packageName"),
                ),
            )
        } catch (e: Exception) {
            Log.w(TAG, "精确闹钟授权页不可用，跳应用详情页", e)
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    /** 电池优化白名单：只引导到系统列表页，不静默申请（PLAN §7.7）。 */
    fun requestBatteryWhitelist() {
        try {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (e: Exception) {
            Log.w(TAG, "电池优化页不可用，跳系统设置", e)
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private companion object {
        const val TAG = "MainActivity"
    }
}
```

### 6.2 首页（组件树、状态只读、0/null 渲染矩阵）

**显示规格（唯一实现 = `ui/Format.kt`，UI 与小组件共用，禁止各算一套）**：数值与单位之间**不留空格**；流量 ≥1GB → 两位小数去尾零 `77.31GB` / `77.3GB` / `7.23GB` / `0GB`，<1GB → 整数 MB `512MB`；语音 `6002分钟`；金额去尾零 `5175.1元` / `0元`；百分比 `9%`；`null` 一律 `—`。导航/次级卡片里的「原值 vs 派生值」两列只是数据来源不同，**格式统一按本条**，不再各写一套文案。

`FormatTest`（19 例）覆盖 null / 0 / 负数防御 / 999MB / 1024MB / 1023MB / 81064657KB / 5175.10 / 0.00 等边界。

**`ui/Format.kt`**

```kotlin
package com.keke.telecomflow.ui

import java.time.Duration
import java.time.Instant
import kotlin.math.roundToLong

/** 原值：接口明确给了 0 就显示 0；缺失显示「—」。 */
fun Long?.kbText(): String = if (this == null) "—" else "${this} KB"

/** 派生量：输入不齐（null）或总量为 0 时一律「—」。 */
fun Long?.gbText(): String = if (this == null) "—" else String.format("%.2f GB", this / 1024.0 / 1024.0)

fun Int?.minuteText(): String = if (this == null) "—" else "$this 分钟"

fun String?.yuanText(): String = this ?: "—"

fun Double?.pctText(): String = if (this == null) "—" else "${(this * 100).roundToLong()}%"

fun Instant?.agoText(now: Instant): String {
    val at = this ?: return "尚无数据"
    val elapsed = Duration.between(at, now)
    val minutes = elapsed.toMinutes()
    return when {
        minutes < 1L -> "刚刚更新"
        minutes < 60L -> "$minutes 分钟前"
        else -> "${minutes / 60} 小时前"
    }
}
```

**`ui/HomeScreen.kt`**

```kotlin
package com.keke.telecomflow.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.data.model.ScheduleState
import com.keke.telecomflow.data.model.TrendView
import com.keke.telecomflow.plan.ForecastState
import com.keke.telecomflow.plan.PlanCalculator
import com.keke.telecomflow.plan.PlanLevel
import com.keke.telecomflow.plan.PlanStatus
import java.time.Instant

data class HomeUiState(
    val summary: FlowSummary?,
    val status: PlanStatus?,
    val dailyAllowanceKb: Double?,
    val forecast: ForecastState?,
    val trend: TrendView?,
    val needsReimport: Boolean,
) {
    companion object {
        fun of(summary: FlowSummary?, schedule: ScheduleState, trend: TrendView?, now: Instant): HomeUiState {
            if (summary == null) {
                return HomeUiState(null, null, null, null, trend, schedule.needsReimport)
            }
            val daysInMonth = PlanCalculator.daysInMonth(now)
            val elapsed = PlanCalculator.elapsedDays(now)
            return HomeUiState(
                summary = summary,
                status = PlanStatus.evaluate(summary, elapsed, daysInMonth),
                dailyAllowanceKb = PlanCalculator.dailyAllowanceKb(summary, elapsed, daysInMonth),
                forecast = PlanCalculator.forecastState(summary, elapsed, daysInMonth, now),
                trend = trend,
                needsReimport = schedule.needsReimport,
            )
        }
    }
}

@Composable
fun HomeScreen(state: HomeUiState, now: Instant, onRefresh: () -> Unit) {
    val summary = state.summary
    LazyColumn(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (state.needsReimport) {
            item { Banner("token 已失效，请重新导入") }
        }
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Text("剩余通用流量", style = MaterialTheme.typography.labelMedium)
                    // 超大字号取原值 commonBalanceKb，null 显示「—」（P5）
                    Text(
                        text = summary?.commonBalanceKb.gbText(),
                        fontSize = 48.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    // 派生量：commonTotalKb 为 null 或 0 时不画环、显示「—」
                    Text(
                        text = PlanCalculator.usageLine(summary, state.status),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = PlanCalculator.allowanceLine(state.dailyAllowanceKb),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = PlanCalculator.statusLabel(state.status),
                        color = Color(PlanCalculator.statusColorArgb(state.status)),
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text("余额", modifier = Modifier.weight(1f)); Text(summary?.balanceYuan.yuanText())
                    }
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text("语音剩余", modifier = Modifier.weight(1f)); Text(summary?.voiceBalanceMin.minuteText())
                    }
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text("短信剩余", modifier = Modifier.weight(1f)); Text(summary?.smsLeft.minuteText())
                    }
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text("套餐已用 / 总量", modifier = Modifier.weight(1f))
                        Text("${summary?.totalAmountUsedKb.gbText()} / ${summary?.totalAmountTotalKb.gbText()}")
                    }
                }
            }
        }
        item { ForecastCard(state.forecast) }
        items(summary?.items ?: emptyList()) { item ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(item.title, fontWeight = FontWeight.Medium)
                    Text("${item.leftTitle} ${item.leftTitleHh ?: "—"} · ${item.rightTitle} ${item.rightTitleHh ?: "—"}")
                }
            }
        }
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(summary?.fetchedAt.agoText(now), style = MaterialTheme.typography.bodySmall)
                Button(onClick = onRefresh) { Text("刷新") }
            }
        }
    }
}

@Composable
private fun Banner(text: String) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Text(text, modifier = Modifier.padding(12.dp), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun ForecastCard(forecast: ForecastState?) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("月底预测", fontWeight = FontWeight.Medium)
            Text(PlanCalculator.forecastText(forecast), style = MaterialTheme.typography.bodySmall)
        }
    }
}
```

0/null 渲染矩阵（首页与小组件共用同一套函数，不许各算一套）：

| 输入 | 原值展示 | 派生展示（进度 / usagePct / 偏差 / 日均 / 预测） |
|---|---|---|
| 字段缺失（`null`） | 「—」 | 「—」；预测区「数据不完整，暂不预测」 |
| 接口明确给 `0` | `0`（数字零） | `commonTotalKb == 0` → 进度 / usagePct / 偏差全部「—」；预测区「按量计费/不限量，无预测」 |
| 正常值 | 原值 | 按 §7 计算 |
| `commonOverKb > 0` | 原值 | 状态恒为「已超量」（N13），不显示偏差 |
| 欠费（PLAN v1.4） | `arrearYuan` 原样（如 `5175.10`） | 商家官方口径一致，显示「5175.1 元」；`null` → 「—」 |
| 语音（PLAN v1.4） | `voiceGeneralBalanceMin`（通用语音，如 6002） | 主显示取通用语音；`voiceDataInfo.balance`（合计 8002）只作回退与明细 |

### 6.3 导入页（粘贴、即时校验、剪贴板全等才清）

**`ui/ImportScreen.kt`**

```kotlin
package com.keke.telecomflow.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.keke.telecomflow.AppGraph
import com.keke.telecomflow.data.PayloadParser
import com.keke.telecomflow.data.ImportResult
import kotlinx.coroutines.launch

@Composable
fun ImportScreen(graph: AppGraph) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var importedPhone by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("把电脑端 get_token.py 打印的 JSON 粘贴到这里（唯一导入路径）")
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth(),
            minLines = 6,
            label = { Text("token_v2.json 内容") },
        )
        Button(
            onClick = {
                scope.launch {
                    when (val result = PayloadParser.parse(text, graph.clock.now())) {
                        is ImportResult.Rejected -> {
                            message = "导入失败：${result.field ?: "-"} ${result.message}"
                            importedPhone = null            // 旧凭据保持原样（N8）
                        }
                        is ImportResult.Ok -> {
                            graph.authStore.write(result.credential)
                            graph.scheduleStore.update {
                                it.copy(
                                    needsReimport = false,
                                    reimportPrompted = false,
                                    failStreak = 0,
                                    nextEligibleAt = null,
                                    acknowledgedImportId = result.credential.importId,
                                )
                            }
                            importedPhone = result.credential.phone
                            message = result.warnings.joinToString("；").ifEmpty { "导入成功" }
                            graph.alarmScheduler.schedule()
                            clearClipboardIfEquals(context, text)
                            text = ""
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("导入") }

        importedPhone?.let { Text("已导入号码：$it") }
        message?.let { Text(it) }
    }
}

/** 只有主剪贴板文本与刚导入的 JSON 全等时才清除（P10）。 */
fun clearClipboardIfEquals(context: Context, importedJson: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    val current = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
    if (current == importedJson) {
        clipboard.clearPrimaryClip()
    }
}
```

### 6.4 设置页

**`ui/SettingsScreen.kt`**（只渲染 + 回调，写操作全部经 `AppGraph`）

```kotlin
package com.keke.telecomflow.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.model.ScheduleState
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * 设置页（PLAN §7.1 / §7.6 / §7.7）：只渲染 + 回调，写操作全部交 `AppGraph`（UI 不自己落盘）。
 *
 * 通知关闭 / 权限被拒都在本页给出降级说明与入口，不反复弹窗；精确闹钟只跳系统授权页，
 * 是否真正可用由 `AlarmScheduler.canScheduleExactNow()` 决定并在下方标注。
 */
@Composable
fun SettingsScreen(
    state: ScheduleState?,
    notificationPermissionGranted: Boolean,
    exactAlarmAvailable: Boolean,
    onIntervalChange: (Duration) -> Unit,
    onQuietToggle: (Boolean) -> Unit,
    onNotifyToggle: (Boolean) -> Unit,
    onExactToggle: (Boolean) -> Unit,
    onRequestExactAlarm: () -> Unit,
    onRequestBatteryWhitelist: () -> Unit,
    onReimport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (state == null) {
        Text("状态读取中…", modifier = modifier.fillMaxSize().padding(16.dp))
        return
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("刷新间隔", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Consts.INTERVAL_OPTIONS_MINUTES.forEach { minutes ->
                Button(
                    onClick = { onIntervalChange(Duration.ofMinutes(minutes)) },
                    enabled = state.baseInterval.toMinutes() != minutes,
                ) { Text("$minutes 分钟") }
            }
        }

        HorizontalDivider()
        ToggleRow(
            label = "夜间静默 ${Consts.QUIET_START_HOUR}:00–${Consts.QUIET_END_HOUR}:00",
            checked = state.quietHoursEnabled,
            onChange = onQuietToggle,
        )
        ToggleRow(
            label = "常驻通知",
            checked = state.notificationsEnabled,
            onChange = onNotifyToggle,
        )
        if (!state.notificationsEnabled) {
            Text(
                "通知已关闭：不建常驻通知、不启前台服务，但定时刷新继续。",
                style = MaterialTheme.typography.bodySmall,
            )
        } else if (!notificationPermissionGranted) {
            Text(
                "通知权限被拒：按「关」降级为「仅组件 + App 内」，定时刷新不受影响。",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(onClick = onRequestBatteryWhitelist, modifier = Modifier.fillMaxWidth()) {
                Text("去系统设置开启通知")
            }
        }

        HorizontalDivider()
        ToggleRow(
            label = "精确刷新（需系统授权）",
            checked = state.exactAlarmEnabled,
            onChange = onExactToggle,
        )
        Text(
            if (exactAlarmAvailable) {
                "精确闹钟可用；关闭或撤销时自动回落 setAndAllowWhileIdle，alarm 链不断。"
            } else {
                "精确闹钟不可用：已回落 setAndAllowWhileIdle。"
            },
            style = MaterialTheme.typography.bodySmall,
        )
        Button(onClick = onRequestExactAlarm, modifier = Modifier.fillMaxWidth()) {
            Text("打开精确闹钟授权页")
        }

        HorizontalDivider()
        Button(onClick = onRequestBatteryWhitelist, modifier = Modifier.fillMaxWidth()) {
            Text("电池优化白名单引导")
        }
        Text(
            "不静默申请，只跳系统页；加入后间隔更接近设定值，未加入时功能不中断。",
            style = MaterialTheme.typography.bodySmall,
        )

        HorizontalDivider()
        Button(onClick = onReimport, modifier = Modifier.fillMaxWidth()) {
            Text("重新导入 token")
        }
        if (state.needsReimport) {
            Text("token 已失效，需要重新导入后才能恢复刷新。", style = MaterialTheme.typography.bodySmall)
        }

        HorizontalDivider()
        Text("下次 alarm：${state.nextAlarmAt.text()}", style = MaterialTheme.typography.bodySmall)
        Text("最近出网：${state.lastAttemptAt.text()}", style = MaterialTheme.typography.bodySmall)
        Text("最近成功：${state.lastSuccessAt.text()}", style = MaterialTheme.typography.bodySmall)
        Text("失败计数：${state.failStreak}", style = MaterialTheme.typography.bodySmall)
        state.nextEligibleAt?.let { eligible ->
            Text("退避至：${eligible.text()}", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private val ALARM_TEXT_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

private fun Instant?.text(): String =
    this?.atZone(CN_ZONE)?.format(ALARM_TEXT_FORMAT) ?: "未排程"
```

设置项的落盘与重排（`AppGraph`，唯一写点）——先写 `ScheduleState`，再按需 `UPDATE` periodic 与重算 alarm：

```kotlin
suspend fun applyInterval(interval: Duration) {
    scheduleStore.update { it.copy(baseInterval = interval) }
    workEnqueuer.ensurePeriodic(interval)
    alarmScheduler.scheduleQuietly()
}

suspend fun setQuietHours(enabled: Boolean) {
    scheduleStore.update { it.copy(quietHoursEnabled = enabled) }
    alarmScheduler.scheduleQuietly()
}

/** 通知开关只影响展示层：关 → 立即 cancel 且不重建；调度与 alarm 不受影响（N2）。 */
suspend fun setNotifications(enabled: Boolean) {
    scheduleStore.update { it.copy(notificationsEnabled = enabled) }
    if (!enabled) notifier.cancel()
}

suspend fun setExactAlarm(enabled: Boolean) {
    scheduleStore.update { it.copy(exactAlarmEnabled = enabled) }
    alarmScheduler.scheduleQuietly()
}
```

### 6.5 常驻通知（`OngoingNotifier`）

**`notify/RefreshNotifier.kt`**（出口接口 + 唯一判定点）

```kotlin
package com.keke.telecomflow.notify

import com.keke.telecomflow.data.model.FlowSummary
import java.time.Instant

/**
 * 通知出口（Coordinator 依赖的唯一缝）：
 * - `update(enabled = false)` 必须 `cancel()` 且**不重建**常驻通知（S2 / N2）；
 * - 权限被拒时只降级（吞掉展示），绝不调起权限请求；后台路径不抛异常。
 */
interface RefreshNotifier {

    fun update(summary: FlowSummary, enabled: Boolean, now: Instant)

    /** 重导入入口：只在 Coordinator 判定「未展示过」后调用一次（N4 的 false→true 去重真源）。 */
    fun showReimportEntry()

    fun cancel()

    /** 权限被拒时的降级动作（只记日志 + cancel，绝不调起权限请求）。 */
    fun onPermissionDenied()
}

/** 通知动作的唯一判定点（纯函数，单测直接断言三种组合）。 */
enum class NotifyAction {
    /** 开关开 + 有权限：展示/更新常驻通知。 */
    SHOW,

    /** 开关关：取消已有通知，不重建。 */
    CANCEL,

    /** 开关开但权限被拒：按「关」降级，不展示也不调权限请求。 */
    SKIP_PERMISSION_DENIED,
}

fun notifyAction(enabled: Boolean, canPost: Boolean): NotifyAction = when {
    !enabled -> NotifyAction.CANCEL
    canPost -> NotifyAction.SHOW
    else -> NotifyAction.SKIP_PERMISSION_DENIED
}
```

**`notify/OngoingNotifier.kt`**

```kotlin
package com.keke.telecomflow.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.util.Log
import com.keke.telecomflow.MainActivity
import com.keke.telecomflow.alarm.ManualRefreshReceiver
import com.keke.telecomflow.core.Consts
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.ui.agoText
import com.keke.telecomflow.ui.gbText
import java.time.Instant

/**
 * 常驻通知：`NotificationManager.notify` + `setOngoing(true)`，**不用前台服务**（PLAN §7.6）。
 *
 * 三种输入组合由 [notifyAction] 一处判定：开关关 → `cancel()` 且不重建（S2 / N2）；
 * 开关开但权限被拒 → 按「关」降级，只记日志不弹窗；权限请求只由前台 Activity 发起。
 */
class OngoingNotifier(private val context: Context) : RefreshNotifier {

    private val manager: NotificationManager? = context.getSystemService(NotificationManager::class.java)

    override fun update(summary: FlowSummary, enabled: Boolean, now: Instant) {
        val action = notifyAction(enabled, canPost())
        if (action != NotifyAction.SHOW) {
            // 关闭 → cancel；权限被拒 → 同一降级路径（cancel + 日志），两条都不重建通知
            if (action == NotifyAction.SKIP_PERMISSION_DENIED) onPermissionDenied() else cancel()
            return
        }

        ensureChannel()
        val contentIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val refreshIntent = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, ManualRefreshReceiver::class.java)
                .setAction(ManualRefreshReceiver.ACTION_MANUAL_REFRESH),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("剩余通用流量 ${summary.commonBalanceKb.gbText()}")
            .setContentText("上次更新：${summary.fetchedAt.agoText(now)}")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(context, android.R.drawable.ic_menu_rotate),
                    "刷新",
                    refreshIntent,
                ).build(),
            )
            .build()
        manager?.notify(Consts.NOTIFICATION_ID, notification)
    }

    override fun showReimportEntry() {
        if (!canPost()) {
            onPermissionDenied()
            return
        }
        ensureChannel()
        val openApp = PendingIntent.getActivity(
            context,
            1,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("token 已失效，需要重新导入")
            .setContentText("粘贴电脑端新生成的 token_v2.json 即可恢复刷新")
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(openApp)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(context, android.R.drawable.ic_menu_upload),
                    "重新导入",
                    openApp,
                ).build(),
            )
            .build()
        manager?.notify(REIMPORT_NOTIFICATION_ID, notification)
    }

    override fun cancel() {
        manager?.cancel(Consts.NOTIFICATION_ID)
    }

    /** 降级路径：只在 App 内提示，不反复弹窗、不后台调权限（PLAN §7.6）。 */
    override fun onPermissionDenied() {
        Log.i(TAG, "通知权限被拒，降级为「仅组件 + App 内」")
        cancel()
    }

    /** 后台路径唯一允许的动作：检测并降级，绝不调起权限请求。 */
    private fun canPost(): Boolean {
        val granted = context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        return granted && manager != null
    }

    private fun ensureChannel() {
        if (manager == null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "流量状态",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "常驻显示剩余通用流量"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private companion object {
        const val CHANNEL_ID = "flow_ongoing"
        const val REIMPORT_NOTIFICATION_ID = 1002
        const val TAG = "OngoingNotifier"
    }
}
```

### 6.6 Glance 小组件（2×1 / 4×1，两个热区）

**`widget/FlowWidget.kt`**

```kotlin
package com.keke.telecomflow.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.defaultWeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.action.actionStartActivity
import com.keke.telecomflow.MainActivity
import com.keke.telecomflow.R
import com.keke.telecomflow.TelecomFlowApp
import com.keke.telecomflow.data.model.FlowSummary
import com.keke.telecomflow.ui.gbText

class FlowWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val graph = (context.applicationContext as TelecomFlowApp).graph
        val summary = runCatching { graph.flowStore.read() }.getOrNull()
        provideContent { FlowWidgetContent(summary) }
    }
}

@Composable
private fun FlowWidgetContent(summary: FlowSummary?) {
    Column(
        // 热区 1：卡片主体 → 打开 App 首页
        modifier = GlanceModifier.fillMaxSize()
            .background(ColorProvider(Color(0xFF101418)))
            .padding(12.dp)
            .clickable(actionStartActivity<MainActivity>()),
    ) {
        Row(modifier = GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = GlanceModifier.defaultWeight()) {
                Text(
                    text = "剩余通用流量",
                    style = TextStyle(fontSize = 12.sp, color = ColorProvider(Color(0xFFB0B8C0))),
                )
                Text(
                    text = summary?.commonBalanceKb.gbText(),
                    style = TextStyle(
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = ColorProvider(Color(0xFFFFFFFF)),
                    ),
                )
                Text(
                    text = summary?.fetchedAt?.toString() ?: "尚无数据",
                    style = TextStyle(fontSize = 10.sp, color = ColorProvider(Color(0xFF88909A))),
                )
            }
            // 热区 2：右上刷新图标 → MANUAL 静默刷新（actionRunCallback 不打开 App、不闪屏）
            Image(
                provider = ImageProvider(R.drawable.ic_refresh),
                contentDescription = "刷新",
                modifier = GlanceModifier.size(24.dp)
                    .clickable(actionRunCallback<WidgetRefreshCallback>()),
            )
        }
    }
}
```

**`widget/FlowWidgetReceiver.kt`**

```kotlin
package com.keke.telecomflow.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import com.keke.telecomflow.TelecomFlowApp

class FlowWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = FlowWidget()
}

/** 组件刷新唯一入口：Worker 成功后主动 updateAll()，系统不参与调度（updatePeriodMillis="0"）。 */
class WidgetUpdater(private val context: Context) {
    suspend fun updateAll() {
        runCatching { FlowWidget().updateAll(context) }
    }
}
```

**`widget/WidgetRefreshCallback.kt`**

```kotlin
package com.keke.telecomflow.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import com.keke.telecomflow.TelecomFlowApp
import com.keke.telecomflow.worker.Trigger

/** 组件刷新键：走 MANUAL（静默，不打开 App）；同时保留广播入口给通知 action 复用。 */
class WidgetRefreshCallback : ActionCallback {

    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val graph = (context.applicationContext as TelecomFlowApp).graph
        graph.refreshCoordinator.request(Trigger.MANUAL)
    }
}
```

`updateAll()` 的触发点唯一：`RefreshCoordinator.handleSuccess()` 末尾（§5.4）。组件本身不出网、不读 `ScheduleState`，只读 `FlowSummary` 缓存；断网时保留上次值。2×1 与 4×1 共用同一布局，靠 `targetCellWidth/Height` + `minResizeWidth/Height` 让系统拉伸；`widget_label` / `widget_description` 放在 `res/values/strings.xml`，`ic_refresh` 是自绘 24dp vector（不引扩展图标包）。

---

## 7. 计算层（`PlanCalculator` 全文）

P4 的 `PlanStatus.evaluate(s, elapsedDays, daysInMonth)` 就是下文的 `PlanStatus.evaluate`：**唯一**状态等级入口，UI 只消费返回值，不各算偏差。`PlanCalculator` 只放其余纯函数（天数、日均、预测、文案）。



**`plan/PlanCalculator.kt`**

```kotlin
package com.keke.telecomflow.plan

import com.keke.telecomflow.core.CN_ZONE
import com.keke.telecomflow.data.model.FlowSummary
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max

enum class PlanLevel { OVER, NOT_APPLICABLE, AMPLE, SLIGHTLY_FAST, FAST }

data class PlanStatus(
    val level: PlanLevel,
    val usagePct: Double?,
    val deviation: Double?,
) {
    companion object {
        /**
         * 状态等级唯一判据（P4）：
         * ① commonOverKb != null && > 0 → OVER（最高优先级，即使 total 缺失）
         * ② total == null || total == 0 || used == null → NOT_APPLICABLE
         * ③ 偏差 ≤ 0 充足 / ≤ 0.15 略快 / > 0.15 偏快
         */
        fun evaluate(summary: FlowSummary, elapsedDays: Double, daysInMonth: Int): PlanStatus {
            val over = summary.commonOverKb
            if (over != null && over > 0L) {
                // 已超量：usagePct / deviation 一律 null（P5 / PLAN §11.2），UI 只显示「已超量」标签
                return PlanStatus(PlanLevel.OVER, null, null)
            }

            val total = summary.commonTotalKb
            val used = summary.commonUsedKb
            if (total == null || total == 0L || used == null) {
                return PlanStatus(PlanLevel.NOT_APPLICABLE, null, null)
            }

            val usagePct = used.toDouble() / total.toDouble()
            val timePct = (elapsedDays / daysInMonth.toDouble()).coerceIn(0.0, 1.0)
            val deviation = usagePct - timePct
            val level = when {
                deviation <= 0.0 -> PlanLevel.AMPLE
                deviation <= PlanCalculator.SLIGHTLY_FAST_THRESHOLD -> PlanLevel.SLIGHTLY_FAST
                else -> PlanLevel.FAST
            }
            return PlanStatus(level, usagePct, deviation)
        }
    }
}

sealed interface ForecastState {
    data object NoTotal : ForecastState          // 「数据不完整，暂不预测」
    data object Metered : ForecastState           // 「按量计费/不限量，无预测」
    data object TooEarly : ForecastState          // 「本月初，暂不预测」
    data object MonthAlmostOver : ForecastState   // 「本月剩余不足半天」
    data class Value(
        val projectedUsedKb: Double,
        val projectedBalanceKb: Double,
        val exhaustDate: LocalDate?,
    ) : ForecastState
}

object PlanCalculator {

    /** 偏差分档阈值（PLAN §11.2）：≤0 充裕；≤0.15 略快；>0.15 偏快。 */
    const val SLIGHTLY_FAST_THRESHOLD: Double = 0.15

    const val MIN_ELAPSED_DAYS_FOR_FORECAST: Double = 2.0
    const val MIN_REMAIN_DAYS: Double = 0.5

    fun daysInMonth(now: Instant, zone: ZoneId = CN_ZONE): Int =
        now.atZone(zone).toLocalDate().lengthOfMonth()

    /** elapsedDays 必须是分数：整数口径会让月末时间进度恒 100%（PLAN §11.1）。 */
    fun elapsedDays(now: Instant, zone: ZoneId = CN_ZONE): Double {
        val local = now.atZone(zone)
        return (local.dayOfMonth - 1).toDouble() + local.toLocalTime().toSecondOfDay().toDouble() / 86_400.0
    }

    fun remainDays(elapsedDays: Double, daysInMonth: Int): Double = daysInMonth.toDouble() - elapsedDays


    /** 日均可用：只在 remainDays ≥ 0.5 且 common* 齐全时有值。 */
    fun dailyAllowanceKb(summary: FlowSummary, elapsedDays: Double, daysInMonth: Int): Double? {
        val balance = summary.commonBalanceKb ?: return null
        if (summary.commonUsedKb == null) return null
        val remain = remainDays(elapsedDays, daysInMonth)
        if (remain < MIN_REMAIN_DAYS) return null
        return balance.toDouble() / remain
    }

    fun forecastState(
        summary: FlowSummary,
        elapsedDays: Double,
        daysInMonth: Int,
        now: Instant,
        zone: ZoneId = CN_ZONE,
    ): ForecastState {
        val used = summary.commonUsedKb
        val balance = summary.commonBalanceKb
        val total = summary.commonTotalKb
        if (used == null || balance == null) return ForecastState.NoTotal
        if (total == null) return ForecastState.NoTotal        // 缺字段 ≠ 0：不预测，不说「按量」
        if (total == 0L) return ForecastState.Metered          // 接口明确给 0 才走「按量/不限量」
        val remain = remainDays(elapsedDays, daysInMonth)
        if (remain < MIN_REMAIN_DAYS) return ForecastState.MonthAlmostOver
        if (elapsedDays < MIN_ELAPSED_DAYS_FOR_FORECAST) return ForecastState.TooEarly

        val ratePerDay = used.toDouble() / max(elapsedDays, MIN_REMAIN_DAYS)
        val projectedUsed = used + ratePerDay * max(remain, 0.0)
        val projectedBalance = balance - ratePerDay * max(remain, 0.0)
        val exhaustDate = if (projectedBalance < 0.0) {
            now.atZone(zone).toLocalDate().plusDays(max(1L, (balance / ratePerDay).toLong()))
        } else {
            null
        }
        return ForecastState.Value(projectedUsed, projectedBalance, exhaustDate)
    }

    // ---- 文案（UI 与小组件共用；不参与计算，禁止在这里二次算偏差） ----

    fun statusLabel(status: PlanStatus?): String = when (status?.level) {
        PlanLevel.OVER -> "已超量"
        PlanLevel.NOT_APPLICABLE -> "不适用"
        PlanLevel.AMPLE -> "充裕"
        PlanLevel.SLIGHTLY_FAST -> "略快"
        PlanLevel.FAST -> "偏快"
        null -> "—"
    }

    /** 0x AARRGGBB：绿 / 黄 / 橙 / 红 / 灰。颜色只是辅助，必须同时有文字标签。 */
    fun statusColorArgb(status: PlanStatus?): Long = when (status?.level) {
        PlanLevel.AMPLE -> 0xFF2E7D32
        PlanLevel.SLIGHTLY_FAST -> 0xFFF9A825
        PlanLevel.FAST -> 0xFFEF6C00
        PlanLevel.OVER -> 0xFFC62828
        else -> 0xFF757575
    }

    fun usageLine(summary: FlowSummary?, status: PlanStatus?): String {
        if (summary == null || status == null) return "—"
        val total = summary.commonTotalKb
        if (total == null || total == 0L) return "—"
        val pct = status.usagePct?.let { "%.0f%%".format(it * 100) } ?: "—"
        val deviation = status.deviation?.let { "%+.1f%%".format(it * 100) } ?: "—"
        return "已用 $pct · 偏差 $deviation"
    }

    fun allowanceLine(dailyAllowanceKb: Double?): String {
        if (dailyAllowanceKb == null) return "日均可用 —"
        return "日均可用 %.1f MB".format(dailyAllowanceKb / 1024.0)
    }

    fun forecastText(forecast: ForecastState?): String = when (forecast) {
        null, ForecastState.NoTotal -> "数据不完整，暂不预测"
        ForecastState.Metered -> "按量计费/不限量，无预测"
        ForecastState.TooEarly -> "本月初，暂不预测"
        ForecastState.MonthAlmostOver -> "本月剩余不足半天"
        is ForecastState.Value -> forecast.exhaustDate?.let { date ->
            "按当前速度，预计 ${date.monthValue} 月 ${date.dayOfMonth} 日左右用尽"
        } ?: "按当前速度，月底剩余约 %.2f GB".format(forecast.projectedBalanceKb / 1024.0 / 1024.0)
    }
}
```

输入不齐时的 null 传播矩阵（任何一格 `null` 都不许变 0、不许除零、不许输出 `NaN` / `Infinity`）：

| 计算 | `commonUsedKb` | `commonBalanceKb` | `commonTotalKb` | `commonOverKb` |
|---|---|---|---|---|
| `usagePct` / 偏差 / 等级 | `null` → `NOT_APPLICABLE` | `null` → `NOT_APPLICABLE`（total 必为 null） | `null` 或 `0` → `NOT_APPLICABLE` | `> 0` → 恒 `OVER` |
| 日均可用 | `null` → `null` | `null` → `null` | 不参与 | 不参与 |
| 月底预测 | `null` → `ForecastState.NoTotal` | `null` → `ForecastState.NoTotal` | `null` → `NoTotal`；`0` → `Metered` | 不参与 |
| `DailySnapshot` | `null` → 不写快照 | `null` → 不写快照 | 不参与 | 不参与 |
| `DailySnapshot.totalAmountUsedKb` | — | — | — | `null` → 不写快照 |

`commonOverKb == 0L`（接口明确给 0）与 `commonOverKb == null`（缺失）都**不是**超量；只有 `> 0` 才是超量。`commonBalanceKb == 0L` 时 UI 文案固定为「通用流量已用尽」（与 `OVER` 分支搭配，N13）。

---

## 8. 时序图

### 8.1 导入 + 启动恢复

```mermaid
sequenceDiagram
    autonumber
    participant U as 用户
    participant S as ImportScreen
    participant P as PayloadParser
    participant A as AuthStore(Keystore)
    participant SS as ScheduleStateStore
    participant AS as AlarmScheduler
    U->>S: 粘贴 token_v2.json 文本，点「导入」
    S->>P: parse(text, now)
    alt 致命项失败（v/必填/at）
        P-->>S: Rejected(field, message)
        S-->>U: 展示具体字段错误（旧凭据逐字节不变，N8）
    else 通过
        P-->>S: Ok(credential, warnings)
        S->>A: write(credential)  // AES-GCM + DataStore 原子写
        S->>SS: update{ needsReimport=false, reimportPrompted=false, failStreak=0, nextEligibleAt=null, acknowledgedImportId=importId }
        S->>AS: schedule()
        S->>S: 主剪贴板文本与刚导入 JSON 全等才 clearPrimaryClip()（P10）
    end
    Note over SS,AS: 两步跨文件非原子；崩溃后由 load() 内幂等恢复兜底
```

### 8.2 alarm 闭环（主通道）

```mermaid
sequenceDiagram
    autonumber
    participant AM as AlarmManager(RTC_WAKEUP)
    participant AR as AlarmReceiver
    participant C as RefreshCoordinator
    participant W as RefreshWorker
    participant API as TelecomApi
    participant SS as ScheduleStateStore
    participant AS as AlarmScheduler
    AM->>AR: REFRESH_ALARM 到点
    AR->>AR: goAsync() + Dispatchers.IO 协程
    AR->>C: request(SCHEDULED)  // 初判 + enqueue(KEEP)
    AR->>AS: schedule()         // finally 之前无条件重排
    AR->>AR: pending.finish()   // finally 恰好一次
    W->>C: runOnce(SCHEDULED)
    C->>SS: load()（内部幂等恢复）
    C->>C: shouldRun(now, state, SCHEDULED, online, hasToken)
    alt Verdict.Skip
        C-->>W: Skipped(reason)（不写 lastAttemptAt，N9）
    else Verdict.Run
        C->>SS: update{ lastAttemptAt = now }
        C->>API: POST qryImportantData
        API-->>C: ApiOutcome
        C->>SS: onSuccess / onOnlineFailure / X201 分支
        C->>AS: schedule()  // 重算 nextAlarmAt
    end
```

### 8.3 手动刷新（APPEND_OR_REPLACE）

```mermaid
sequenceDiagram
    autonumber
    participant U as 用户/组件键/通知 action
    participant C as RefreshCoordinator
    participant W as WorkManager
    participant WK as RefreshWorker(MANUAL)
    participant SS as ScheduleStateStore
    U->>C: request(MANUAL)
    C->>C: 初判（防抖 / token / 离线）
    C->>W: enqueueUniqueWork(refresh-once, APPEND_OR_REPLACE)
    W->>WK: 在途任务完成后执行追加任务
    WK->>SS: load()
    WK->>WK: 权威闸门（距 lastAttemptAt < 30s → DEBOUNCED）
    alt DEBOUNCED
        WK-->>U: 展示刚完成的缓存，无第二次 POST（S15 ③）
    else Run
        WK->>SS: lastAttemptAt = now
        WK->>WK: POST，恰好多 1 次请求（S15 ④）
    end
```

### 8.4 失败退避

```mermaid
sequenceDiagram
    autonumber
    participant C as RefreshCoordinator
    participant API as TelecomApi
    participant SS as ScheduleStateStore
    participant AS as AlarmScheduler
    C->>API: POST（Gate 已 Run，不再复检网络）
    alt 5xx / 超时 / 解析异常
        API-->>C: HttpError / ParseError
        C->>SS: failStreak+1；nextEligibleAt = now + 1×/2×/4× baseInterval
        C->>AS: schedule() → nextAlarmCandidate 取两门槛更晚者（此处为 nextEligibleAt）
    else X201 / 服务端 X110
        API-->>C: AuthX201 / AuthX110
        C->>SS: needsReimport=true；nextEligibleAt=null；failStreak 不变；lastAttemptAt 不回滚
        C->>AS: schedule()（继续自恢复但不出网）
    else 成功
        API-->>C: Success
        C->>SS: lastSuccessAt=now；failStreak=0；nextEligibleAt=null
        C->>AS: schedule() → lastSuccessAt + baseInterval
    end
```

---

## 9. 测试计划

### 9.1 单测清单（S1–S17 / N1–N13 全覆盖，一行一条）

命令前缀统一为 `cd android &&`；JVM 单测形如 `./gradlew :app:testDebugUnitTest --tests "<FQCN>.<method>"`，真机用例形如 `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=<FQCN>`。所有 JVM 用例跑在 `src/test`，不依赖 Android 运行时（纯 `java.time` + `kotlinx.serialization` + DataStore core）。

| 编号 | 断言（一句话） | 测试类#方法 | 命令 |
|---|---|---|---|
| S1 | 通知开关=开：有活动常驻通知且 action 触发 MANUAL 在 ≥30 s 窗口外即使不到最小间隔也执行 | `device.NotificationSwitchTest#ongoingNotificationVisibleWithRefreshAction` | `cd android && ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.keke.telecomflow.device.NotificationSwitchTest` |
| S2 | 通知开关=关：活动通知段无本应用条目，调度继续、`nextAlarmAt` 非空 | `device.NotificationSwitchTest#notificationOffKeepsScheduling` | `cd android && ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.keke.telecomflow.device.NotificationSwitchTest` |
| S3 | 静默期内 `SCHEDULED`/`BOOT`/`RESUME_UNLOCK`/`CONNECTIVITY` → `Skip(QUIET_HOURS)`，`MANUAL` → `Run` | `gate.RefreshGateTest#quietHours_blocksScheduled_allowsManual` | `cd android && ./gradlew :app:testDebugUnitTest --tests "com.keke.telecomflow.gate.RefreshGateTest.quietHours_blocksScheduled_allowsManual"` |
| S4 | 静默期外 `SCHEDULED` 到点 `Run`，间隔改动后 alarm 重算 | `gate.RefreshGateTest#outsideQuietHours_scheduledRuns` | `cd android && ./gradlew :app:testDebugUnitTest --tests "com.keke.telecomflow.gate.RefreshGateTest.outsideQuietHours_scheduledRuns"` |
| S5 | 离线 → `Skip(OFFLINE)`，四字段不变 | `gate.RefreshGateTest#offline_returnsOfflineSkip` | `cd android && ./gradlew :app:testDebugUnitTest --tests "com.keke.telecomflow.gate.RefreshGateTest.offline_returnsOfflineSkip"` |
| S6 | `X201` → `needsReimport=true`、`nextEligibleAt=null`、`failStreak` 不增、重导入入口只出现一次 | `worker.CoordinatorFlowTest#x201_keepsFailStreak_exitsBackoff_promptsOnce_andDoesNotAdvanceAttempt` | `cd android && ./gradlew :app:testDebugUnitTest --tests "com.keke.telecomflow.worker.CoordinatorFlowTest.x201_setsNeedsReimportOnce_withoutBackoff"` |
| S7 | 白名单有无都只记录触发间隔分布，不崩溃且有陈旧提示 | `device.AlarmChainTest#intervalDistributionRecorded` | `cd android && ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.keke.telecomflow.device.AlarmChainTest` |
| S8 | 回前台补刷不改既有 `nextAlarmAt`；被 `TOO_SOON` 时 `lastAttemptAt` 不变；无自建服务 | `device.BackgroundForegroundTest#resumeDoesNotRescheduleAlarm` | `cd android && ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.keke.telecomflow.device.BackgroundForegroundTest` |
| S9 | `commonTotalKb` 为 `null` 与 `0` 两种情况都不做除法、显示「—」、无 NaN/Infinity | `plan.PlanCalculatorTest#totalZeroOrNull_noDivision` | `cd android && ./gradlew :app:testDebugUnitTest --tests "com.keke.telecomflow.plan.PlanCalculatorTest.totalZeroOrNull_noDivision"` |
| S10 | 通知权限被拒 → 降级「仅组件 + App 内」并提示，不崩溃 | `device.PermissionTest#deniedFallsBackToWidgetOnly` | `cd android && ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.keke.telecomflow.device.PermissionTest` |
| S11 | 首装三个时间字段为 null：不触发 `TOO_SOON`，但仍受 token/离线/防抖/静默期/退避约束 | `gate.RefreshGateTest#firstInstall_nullTimestamps_noTooSoon` | `cd android && ./gradlew :app:testDebugUnitTest --tests "com.keke.telecomflow.gate.RefreshGateTest.firstInstall_nullTimestamps_noTooSoon"` |
| S12 | 未知字段落 `null` 不写 0，`flowList` 四分支数值正确 | `parser.FlowParserTest#missingNodes_areNull` | `cd android && ./gradlew :app:testDebugUnitTest --tests "com.keke.telecomflow.parser.FlowParserTest.missingNodes_areNull"` |
| S13 | 精确闹钟未授权 / 运行中被撤销 → 回落 `setAndAllowWhileIdle`，alarm 链不断 | `device.AlarmChainTest#exactAlarmRevoked_fallsBack` | `cd android && ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.keke.telecomflow.device.AlarmChainTest` |
| S14 | 进程被杀后网络恢复无立即出网；下一次出网发生在 `nextAlarmAt` 到点 | `device.ProcessDeathTest#noCallbackAfterProcessDeath` | `cd android && ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.keke.telecomflow.device.ProcessDeathTest` |
| S15 | 在途任务不被取消；追加任务 `input trigger=MANUAL` 再过闸；<30 s 无第二次 POST，≥30 s 恰好多 1 次 | `device.ManualAppendTest#manualAppendRespectsDebounce` | `cd android && ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.keke.telecomflow.device.ManualAppendTest` |
| S16 | 无效导入原子拒绝：auth 前后 sha256 一致、`importId` 不变、无新文件 | `parser.PayloadParserTest#invalidPayloads_rejected` | `cd android && ./gradlew :app:testDebugUnitTest --tests "com.keke.telecomflow.parser.PayloadParserTest.invalidPayloads_rejected"` |
| S17 | 时钟回拨 / 早触发：`clockRewound` 守卫跳过 DEBOUNCED/BACKOFF/TOO_SOON，在线有 token 时仍 `Run` | `gate.RefreshGateTest#clockRewound_skipsTimeChecks` | `cd android && ./gradlew :app:testDebugUnitTest --tests "com.keke.telecomflow.gate.RefreshGateTest.clockRewound_skipsTimeChecks"` |
| N1 | 静默期 00:00–07:00 内定时类触发零出网、`lastAttemptAt` 不推进 | `gate.RefreshGateTest#quietHours_blocksScheduled_allowsManual` | `cd android && ./gradlew :app:testDebugUnitTest --tests "com.keke.telecomflow.gate.RefreshGateTest.quietHours_blocksScheduled_allowsManual"` |
| N2 | 通知关：不创建通知、无自建服务、调度继续（Run 与 `nextAlarmAt` 为证） | `device.NotificationSwitchTest#notificationOffKeepsScheduling` | `cd android && ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.keke.telecomflow.device.NotificationSwitchTest` |
| N3 | Gate 前离线：`failStreak`/`lastAttemptAt`/`lastSuccessAt`/`nextEligibleAt` 四字段前后不变 | `worker.CoordinatorFlowTest#skip_offline_writesNothing_andNeverPosts` | `cd android && ./gradlew :app:testDebugUnitTest --tests "com.keke.telecomflow.worker.CoordinatorFlowTest.offline_skipKeepsFourFields"` |
| N4 | `X201` 退出退避且不计数：`nextEligibleAt` 变 null、`failStreak` 仍为 1、后续 Skip 不推进、重导入后清零 | `worker.CoordinatorFlowTest#x201_keepsFailStreak_exitsBackoff_promptsOnce_andDoesNotAdvanceAttempt` | `cd android && ./gradlew :app:testDebugUnitTest --tests "com.keke.telecomflow.worker.CoordinatorFlowTest.x201_keepsFailStreak_andNullsBackoff"` |
| N5 | `commonTotalKb` 为 `null` / `0` 均无除法、无 NaN/Infinity、文案「—」 | `plan.PlanCalculatorTest#totalZeroOrNull_noDivision` | `cd android && ./gradlew :app:testDebugUnitTest --tests "com.keke.telecomflow.plan.PlanCalculatorTest.totalZeroOrNull_noDivision"` |
| N6 | 原始 JSON 不写 DataStore；`releaseLike` 下 `cache/last_raw.json` 不存在 | `device.RawCacheTest#releaseLikeDoesNotWriteRawCache` | `cd android && ./gradlew :app:connectedReleaseLikeAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.keke.telecomflow.device.RawCacheTest` |
| N7 | `allowBackup=false` 且坏密文不崩：清凭据 + 进导入页 | `device.KeystoreRecoveryTest#badCipherTriggersReimport` | `cd android && ./gradlew :app:connectedReleaseLikeAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.keke.telecomflow.device.KeystoreRecoveryTest` |
| N8 | 无效导入不覆盖旧凭据、不生成 importId、不写任何文件 | `parser.PayloadParserTest#invalidPayloads_rejected` | `cd android && ./gradlew :app:testDebugUnitTest --tests "com.keke.telecomflow.parser.PayloadParserTest.invalidPayloads_rejected"` |
| N9 | 六类 Skip 都不更新 `lastAttemptAt`；`nextAlarmAt` 有效、不早于 `now+30 s` | `gate.RefreshGateTest#allSkipReasons_keepLastAttemptAt` | `cd android && ./gradlew :app:testDebugUnitTest --tests "com.keke.telecomflow.gate.RefreshGateTest.allSkipReasons_keepLastAttemptAt"` |
| N10 | 缺节点落 null（字面 0 视为失败）；分支 ② 的推导零不扩散 | `parser.FlowParserTest#missingNodes_areNull` | `cd android && ./gradlew :app:testDebugUnitTest --tests "com.keke.telecomflow.parser.FlowParserTest.missingNodes_areNull"` |
| N11 | 早触发三例：`now = lastSuccessAt+baseInterval-3 s` → `Run`；`-6 s` → `Skip(TOO_SOON)` 且 `lastAttemptAt` 不变；`lastAttemptAt = now+1 h`（非静默期）→ `Run`；三例重排后 `nextAlarmAt ≥ now+MIN_ALARM_LEAD`，`dumpsys alarm` 仅一条本应用条目 | `alarm.AlarmCandidateTest#minLeadFloorAndSkew` | `cd android && ./gradlew :app:testDebugUnitTest --tests "com.keke.telecomflow.alarm.AlarmCandidateTest.minLeadFloorAndSkew"` |
| N12 | 不启动 Activity 时 `ScheduleStateStore.load()` 内部完成恢复（`needsReimport` 被复位、`acknowledgedImportId` 更新） | `device.BackgroundRecoveryTest#recoveryRunsWithoutActivity` | `cd android && ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.keke.telecomflow.device.BackgroundRecoveryTest` |
| N13 | `commonOverKb > 0` 时恒 `OVER`（即使 `commonTotalKb == null`），`deviation == null`，不抛异常 | `plan.PlanCalculatorTest#overTakesPrecedence` | `cd android && ./gradlew :app:testDebugUnitTest --tests "com.keke.telecomflow.plan.PlanCalculatorTest.overTakesPrecedence"` |
| S18（v1.4） | 语音主口径取通用：真实 fixture → `voiceGeneralBalanceMin=6002`、`voiceDedicatedBalanceMin=2000`、`voiceBalanceMin`（合计）仍 `8002`；删掉「通用」条目 → 回落合计；`"0"` 读成 0、`""` 读成 null | `data.FlowParserTest#realFixture_numericStringsParsed_emptyAndMissingAreNull` / `#voiceBars_withoutGeneral_fallsBackToVoiceDataInfo` / `#literalZeroString_isZero_notNull` | `gw <repo>/android :app:testDebugUnitTest --tests "com.keke.telecomflow.data.FlowParserTest"` |
| S19（v1.4） | 欠费取 arrear：`arrear="5175.10"` 优先于 `balance="0.00"`；arrear 缺失/空串 → 回落 `balance`；旧 JSON（无新键）反序列化不崩且新字段为 null | `data.FlowParserTest#arrear_missingOrEmpty_fallsBackToBalance` / `data.FlowSummaryCompatTest#oldFlowJson_withoutNewFields_decodesWithNulls` | `gw <repo>/android :app:testDebugUnitTest --tests "com.keke.telecomflow.data.*"` |
| S20（M2 本轮） | 写序：Run 同一 edit 先写 `lastAttemptAt` → 再 POST → 成功后先 `lastSuccessAt` 后 `fetchedAt`（事件序 6 项逐项比对）；`Skip(OFFLINE/DEBOUNCED/QUIET_HOURS)` 零写 | `worker.CoordinatorFlowTest#run_recordsWriteOrder_attemptThenPost_thenSuccessThenSummary` / `#run_doesNotWriteFetchedAtBeforeScheduleState` / `#skip_offline_writesNothing_andNeverPosts` / `#skip_debounced_insideThirtySeconds_writesNothing` | `gw <repo>/android :app:testDebugUnitTest --tests "com.keke.telecomflow.worker.CoordinatorFlowTest"` |
| S21（M2 本轮） | 在线失败只加 `failStreak`/`nextEligibleAt`，不动 `lastSuccessAt`、不写 UI 镜像；成功清零退避 | `worker.CoordinatorFlowTest#failure_incrementsStreak_andKeepsLastSuccess` / `#success_clearsBackoffAndFailStreak` | 同上 |
| S22（M2 本轮） | MANUAL 在静默期内入队、定时类不入队；`request()` 永不出网点（只入队）；退避窗口内 MANUAL 可出网并对 X201 退出退避 | `#request_manualInQuietHours_enqueues_butScheduledDoesNot` / `#request_neverPostsDirectly_onlyEnqueues` / `#x201_keepsFailStreak_exitsBackoff_promptsOnce_andDoesNotAdvanceAttempt` | 同上 |
| S23（M2 本轮） | unique work 名与策略：`refresh-once`/`refresh-periodic` 常量、`MANUAL=APPEND_OR_REPLACE` 其余 `KEEP`（5 个 Trigger 逐格）、input trigger 往返、周期硬下限 15 分钟不写 0 | `worker.WorkEnqueuerPolicyTest`（4 例） | `gw <repo>/android :app:testDebugUnitTest --tests "com.keke.telecomflow.worker.WorkEnqueuerPolicyTest"` |
| S24（M2 本轮） | 通知开关/权限三态判定：开关关=CANCEL（即使有权限）、开关开+权限拒=降级不展示、开关开+有权限=SHOW | `notify.NotifyActionTest`（3 例） | `gw <repo>/android :app:testDebugUnitTest --tests "com.keke.telecomflow.notify.NotifyActionTest"` |
| S25（M2 尾巴） | 回连去重：在途时重复 `onAvailable` 合并（只发 1 次 `CONNECTIVITY` 请求），完成后可再次触发；请求抛异常时上报 `onFailure`、不冒泡、不卡死 | `net.ConnectivityDispatcherTest#repeatedCallbacks_whileInFlight_requestOnlyOnce` / `#failure_doesNotLeaveTheGateStuck_andIsReportedNotThrown` | `gw <repo>/android :app:testDebugUnitTest --tests "com.keke.telecomflow.net.ConnectivityDispatcherTest"` |
| S26（M2 尾巴） | 无凭据时 `CONNECTIVITY` 与其它触发源一致：不入队、不出网、只落 `needsReimport`，调度四字段不变 | `worker.CoordinatorFlowTest#request_connectivityWithoutCredential_doesNotEnqueue_andMarksReimport` | `gw <repo>/android :app:testDebugUnitTest --tests "com.keke.telecomflow.worker.CoordinatorFlowTest"` |

`S17` / `N11` 配套的两个断言方向：**闸门侧**用 `SCHEDULED_SKEW` 容忍 5 秒内的提前投递（`-3 s` → `Run`，避免早触发被判 `TOO_SOON` 而空转一个周期；`-6 s` 超出容差 → `Skip(TOO_SOON)` 且 `lastAttemptAt` 不变）；**排程侧**用 `MIN_ALARM_LEAD` 保证候选不落在过去（`nextAlarmCandidate` 末尾的 `maxOf(候选, now + MIN_ALARM_LEAD)`）。`lastAttemptAt = now + 1 h`（非静默期注入，如 14:00）时 `clockRewound` 守卫生效 → `Run`，与上面两例一起构成 N11 的三例。两条都在上表各有一行。

### 9.2 instrumentation 清单

| 测试类 | 覆盖 | 关键断言 |
|---|---|---|
| `device.KeystoreRecoveryTest` | N7 | `KeyStore.deleteEntry(KEY_ALIAS)` 或向 `auth.preferences_pb` 注入坏密文 → `AEADBadTagException` 路径；断言 `read() == null`、`needsReimport=true`、无崩溃、后续导入可恢复 |
| `device.BackgroundRecoveryTest` | N12 | 只用 `InstrumentationRegistry` 的 target context 直接 `ScheduleStateStore(appContext.scheduleDataStore, …).load()`，**不启动任何 Activity**；断言恢复写入了 `acknowledgedImportId` 并复位 `needsReimport` |
| `device.RawCacheTest` | N6 | `releaseLike` 变体下刷新若干次，`run-as` 断言 `cache/last_raw.json` 不存在；debug 变体断言存在 |
| `device.NotificationSwitchTest` | S1/S2/N2 | `dumpsys notification --noredact` 只读**活动通知**段；`dumpsys activity services` 无自建服务 |
| `device.AlarmChainTest` | S7/S13/N9 | `dumpsys alarm` 有且仅有一条本应用条目；撤销精确闹钟授权后仍有一条 |
| `device.ManualAppendTest`（已落地） | S15 | 两次 `enqueueOnce(MANUAL)` 后 `getWorkInfosForUniqueWork("refresh-once")` 非空、非终态记录 ∈ 1..2（同一条链最多「在跑一条 + 排队一条」）、最新一条不是 `CANCELLED`；测试结束 `cancelUniqueWork` 清场。「< 30 s 无第二次 POST」由 `CoordinatorFlowTest#skip_debounced_insideThirtySeconds_writesNothing` 覆盖 |
| `device.ProcessDeathTest` | S14 | `am force-stop` 后恢复网络，`netstats` 无新增出网 |
| `device.PermissionTest` | S10 | 拒绝 `POST_NOTIFICATIONS` 后无崩溃、通知取消、组件仍刷新 |
| `device.WidgetHotZoneTest` | 小组件 2 热区（P7） | 主体 → `MainActivity`；右上图标 → 不启动 Activity 且请求计数 +1 |
| `device.SettingsEntryTest`（已落地） | S7 白名单 / 精确闹钟引导 | 只断言 `SettingsIntents` 的 action 与 data：白名单 `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` 且**无 `package:` data**（即「跳系统页」而非静默申请）；精确闹钟 `ACTION_REQUEST_SCHEDULE_EXACT_ALARM` + `package:<pkg>`；兜底 apps details 可解析。不打开系统设置、不改设备状态 |
| `device.NotifyPermissionTest`（已落地） | S10 / N2 | 用设备**真实**授权态驱动 `notifyAction`：有权限 → `SHOW`、被拒 → `SKIP_PERMISSION_DENIED`；开关关 → `CANCEL`，且 `OngoingNotifier.update(enabled=false)` 后 `NotificationManager.activeNotifications` 无 1001 条目、`onPermissionDenied()` 不抛 |

运行方式（示例）：

```bash
cd android
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.keke.telecomflow.device.BackgroundRecoveryTest
./gradlew :app:connectedReleaseLikeAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.keke.telecomflow.device.KeystoreRecoveryTest
```

**M2 收口时 S 矩阵剩余 5 行的状态（真机证据取 `10AG960U320021M`，2026-12-02 21:47–21:55）**

| 行 | 状态 | 断言与证据 | 若未闭合：首条补测命令 |
|---|---|---|---|
| S1 | PASS | `tools/probe_device.sh notify` → `active_count: 1`、`id=1001`、`channel=flow_ongoing`、`flags=ONGOING_EVENT\|ONLY_ALERT_ONCE`、`actions=1`、`android.title=剩余通用流量 77.3GB`；开关关→开一次后立即重建（`AppGraph.setNotifications` 用现有 `FlowSummary` 重发，无需等下次刷新） | — |
| S2 | PASS | 设置页关开关 → `schedule` 的 `notificationsEnabled=false`、`active_count: 0`、`dumpsys activity services` 为 `(nothing)`、`nextAlarmAt`/`lastAttemptAt`/`lastSuccessAt` 全不变；再开回 true → 通知立即重建 | — |
| S7 | PASS（可断言替代） | `device.SettingsEntryTest` 4 例：白名单 Intent 仅列表页且无 `package:` data（非静默申请）、精确闹钟 Intent 带 `package:<pkg>`、兜底 apps-details 可解析；真机设置页引导按钮渲染可见 | 交互层人工确认：`adb shell am start -a android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS` |
| S10 | PASS（可断言替代） | `device.NotifyPermissionTest` 2 例：按设备真实授权态断言 `SHOW` / `SKIP_PERMISSION_DENIED`；开关关后活动通知无 1001 条目；`onPermissionDenied()` 不抛 | 真实拒绝路径（需用户在系统弹窗点拒绝）：`adb shell pm revoke com.keke.telecomflow android.permission.POST_NOTIFICATIONS` 后重跑该类 |
| S14 | PASS（进程存活面）/ pending（进程死亡面） | `net.ConnectivityDispatcherTest` 2 例证明回连→一次 `CONNECTIVITY`（抖合并、异常不崩）；`CoordinatorFlowTest#request_connectivityWithoutCredential_…` 证明无凭据时回连不出网 | 进程死亡面：`adb shell am force-stop com.keke.telecomflow` → 开关飞行模式再恢复 → `tools/probe_device.sh netstats` 两次差值为 0，下一次出网在 `nextAlarmAt` 到点 |
| S15 | PASS | `device.ManualAppendTest`（同一条 unique 链、非终态 1..2、最新非 CANCELLED）+ `WorkEnqueuerPolicyTest#oncePolicy_manualAppendsOthersKeep`（策略逐格）+ `CoordinatorFlowTest#skip_debounced_insideThirtySeconds_writesNothing`（<30 s 无第二次 POST） | — |

**无 UTP 依赖时的运行方式（本机实测）**：`connectedDebugAndroidTest` 会去 Maven 拉
`org.junit.platform:junit-platform-launcher`（UTP 依赖），本机 toolchain 无外网时失败。等价做法是先装
`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`，再用 `am instrument` 直跑：

```bash
adb -s <serial> install -r android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s <serial> shell am instrument -w \
  -e class com.keke.telecomflow.device.SettingsEntryTest,com.keke.telecomflow.device.NotifyPermissionTest,com.keke.telecomflow.device.ManualAppendTest \
  com.keke.telecomflow.test/androidx.test.runner.AndroidJUnitRunner
```

`releaseLike` 变体必须参与 instrumentation：N6/N7 只能用「`debuggable=true` 但 `RAW_CACHE_ENABLED=false` / 与 release 同 minify」的变体做等价证明（真 release 无法 `run-as`）。为此 `android/app/build.gradle.kts` 不需要额外配置——`releaseLike` 本身 `isDebuggable = true`，`connectedReleaseLikeAndroidTest` 任务由 AGP 按 buildType 自动生成。

### 9.3 真机取证（命令可复制）

```bash
PKG=com.keke.telecomflow
# 1) 一次拉取 4 个 preferences_pb（auth 只有 debug/releaseLike 能 run-as）
ADB=${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb
for f in auth schedule flow daily; do
  "$ADB" shell run-as $PKG cat files/datastore/$f.preferences_pb > /tmp/$f.preferences_pb
done

# 2) 解析成 JSON（附录 A 脚本；纯标准库，Python 3.9 可跑）
python3 tools/pb_state.py /tmp                       # 四个文件 → 一个 JSON 对象
python3 tools/pb_state.py /tmp --file schedule       # 只看 schedule.preferences_pb
python3 tools/pb_state.py /tmp --field lastAttemptAt # 只取值，便于前后 diff

# 3) N8：整文件 sha256 只用于 auth
"$ADB" shell run-as $PKG sha256sum files/datastore/auth.preferences_pb

# 4) alarm 链与静默期重排
"$ADB" shell dumpsys alarm | grep -A6 "$PKG" | head -40

# 5) 通知（只读活动通知段，不读历史/records）
"$ADB" shell dumpsys notification --noredact | sed -n "/$PKG/,+40p"

# 6) 无前台服务
"$ADB" shell dumpsys activity services $PKG

# 7) 近似出网证据（仅辅助，主证据读状态文件）
"$ADB" shell dumpsys netstats detail | grep -A3 "$PKG" | head -20

# 8) RAWCACHE：debug 应存在，releaseLike 断言不存在
"$ADB" shell run-as $PKG sh -c 'ls -l cache/last_raw.json'
```

取证纪律（`PLAN.md` §15.2）：状态读取统一走 `run-as` + `pb_state.py` 解析后比对字段；`nextAlarmAt` 单列断言（允许提前/延后，不要求单调）；`logcat` 与退出码只能作辅助。

### 9.4 回归清单（每次交付全跑，追加行不留空）

| 症状 | 断言 | 守卫条件 | 关联任务 |
|---|---|---|---|
| 首页「剩余通用语音」显示 8002（合计）而不是官方 6002 | `voiceGeneralBalanceMin == 6002` 且 `voiceBalanceMin == 8002`（真实 fixture） | `voiceBars` 里存在标题含「通用」的条目；官方小程序主界面同屏对账 | task-8（v1.4 口径） |
| 首页「当前欠费」显示 0.00 而不是 5175.1 | `arrearYuan == "5175.10"`（`balance="0.00"` 只作原值保留） | `indexBalanceDataInfo.arrear` 非空；官方小程序主界面同屏对账 | task-8（v1.4 口径） |
| alarm 到点直接出网、静默期仍发请求（F1） | `grep -rn "shouldRun" android/app/src/main/java` 只有 `worker/RefreshCoordinator.kt` 两处调用；`grep -rn "refreshOnce" android/app/src/main/java` 为 0；receiver 全部 `coordinator.request(Trigger.X)` | 任一 receiver 出现 `api.query`/`refreshOnce` 即回归 | task-4（F1） |
| Skip 仍推进 `lastAttemptAt`（N9） | `CoordinatorFlowTest#skip_offline_writesNothing_andNeverPosts` 断言 `store.updateCalls == 0` 且四字段前后相等 | Gate 分支被搬进 Write 侧或 Coordinator 提前写 `lastAttemptAt` | task-4（F1） |
| UI 比调度真源更新（`fetchedAt` 先于 `lastSuccessAt`） | `CoordinatorFlowTest#run_recordsWriteOrder_attemptThenPost_thenSuccessThenSummary` 事件序 6 项固定 | 有人把 `flowStore.write` 提到 `onSuccess` 之前 | task-4（F1） |
| X201 进退避 / 重复提示 | `#x201_keepsFailStreak_exitsBackoff_promptsOnce_andDoesNotAdvanceAttempt`：`failStreak` 仍 1、`nextEligibleAt == null`、`reimportEntries == 1` | `handleAuthInvalid` 改走 `onOnlineFailure` 或去掉 `reimportPrompted` 去重 | task-4（F1） |
| 通知关了还在建常驻通知（N2 / S2） | `NotifyActionTest#switchOff_cancels_evenWithPermission`；真机 `dumpsys notification` 活动段无本包条目 + `dumpsys activity services` 无本包服务 | `OngoingNotifier.update` 忽略 `enabled` 或新增前台服务 | task-4 |

每条修复追加一行（症状 / 断言 / 守卫条件 / 关联任务）。

---

## 10. 里程碑施工清单（M0–M7）

| 阶段 | 任务 | 产出文件 | 命令 | DoD（可断言） | 证据路径 |
|---|---|---|---|---|---|
| M0 | 环境前置（装 `android-37`、接真机）、`get_token.py` spike、真实响应落 fixtures、字段表、`ShiftTest`/`TimestampTest`、`pb_state.py` | `tools/get_token.py`、`tools/fixtures/*.json`、`tools/pb_state.py`、`test/.../ShiftTest.kt`、`test/.../TimestampTest.kt` | `source $ANDROID_TOOLCHAIN_HOME/env.sh`；`python3 tools/get_token.py`；`$ANDROID_TOOLCHAIN_HOME/gw android :app:testDebugUnitTest --tests "com.keke.telecomflow.core.ShiftTest"` | `$ANDROID_HOME/platforms` 含 `android-37`；`adb devices` 有 `device`；`token_v2.json` 生成且 `chmod 600`；`ShiftTest`/`TimestampTest` 全绿；字段表包含短信节点结论 | `tools/fixtures/qryImportantData.sample.json`、`tools/token_v2.json`（不入库）、测试报告 `android/app/build/reports/tests/testDebugUnitTest/` |
| M1 | App 骨架、手动粘贴导入（唯一路径）、`AuthCredential` 有效值解析 + `importId`、单次查询渲染 | `TelecomFlowApp.kt`、`AppGraph.kt`、`MainActivity.kt`、`data/*`、`net/*`、`ui/HomeScreen.kt`、`ui/ImportScreen.kt` | `cd android && ./gradlew :app:assembleDebug && adb install -r app/build/outputs/apk/debug/app-debug.apk` | 首页数字与电信小程序完全一致；同一 JSON 可重复导入；无效 payload 不覆盖旧凭据（N8）；两条启动恢复单测通过 | `adb shell run-as com.keke.telecomflow cat files/datastore/auth.preferences_pb`、`schedule.preferences_pb` |
| M2 | 调度链（`AlarmScheduler` + `AlarmReceiver` + `RefreshWorker` + `RefreshGate` + `ScheduleState`）、静默期、常驻通知、手动刷新、精确闹钟回落、`X201` 重导入、流量包明细 | `alarm/*`、`worker/*`、`notify/OngoingNotifier.kt`、`res/values/strings.xml` | `cd android && ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.keke.telecomflow.device.AlarmChainTest` | 触发链无重复无断链（N9）；00:00–07:00 零出网（N1）；通知关后调度照常（N2）；`X201` 只提示一次（N4）；离线状态不变（N3）；精确闹钟撤销不破链（S13） | `dumpsys alarm`、`dumpsys notification --noredact`、`schedule.preferences_pb` |
| M3 | Glance 小组件 2×1 / 4×1，主体/刷新键双热区 | `widget/FlowWidget.kt`、`widget/FlowWidgetReceiver.kt`、`widget/WidgetRefreshCallback.kt`、`res/xml/flow_widget_info.xml`、`res/drawable/ic_refresh.xml` | `cd android && ./gradlew :app:assembleDebug` | 卡片与缓存同步；断网保留上次值；刷新键不打开 App（`dumpsys activity activities` 无新启动） | 桌面截图 + `dumpsys appwidget` |
| M4 | 日均可用、月底预测、分级色、31 天快照与趋势提示 | `plan/PlanCalculator.kt`、`data/SnapshotStore.kt`、`ui/HomeScreen.kt` | `cd android && ./gradlew :app:testDebugUnitTest --tests "com.keke.telecomflow.plan.PlanCalculatorTest"` | 公式与手算一致；`null` 与 `0` 都不崩（N5/N10/N13）；月初 1–2 日不预测；跨月清空；缺必需数据不写快照 | `daily.preferences_pb` 解析结果、单测报告 |
| M5 | vivo 小组件与负一屏适配（依赖 `PLAN.md` §10.2 的 Q1–Q5） | 调研结论文档（追加到 `PLAN.md` §10.2 或独立 `tools/research-m5.md`） | 真机操作 + `adb shell dumpsys appwidget` | 负一屏可展示；不可行时给出替代路径结论 | 截图 + `dumpsys appwidget` |
| M6 | 稳定性：退避重试、离线回连、开机自恢复、解锁补刷、白名单引导、Release 签名 | `worker/Backoff.kt` 已就位；新增回连与白名单引导代码 | `cd android && ./gradlew :app:connectedDebugAndroidTest` | 重启后自动恢复；飞行模式切换不拖长退避；连续运行 3 天无异常；进程被杀后下一 alarm 恢复 | `dumpsys alarm` 间隔分布、`netstats` |
| M7 | 体积门禁与发布：R8 混淆/裁剪、单 ABI、资源裁剪、门禁脚本、签名 APK | `android/app/build.gradle.kts`（已含配置）、`tools/check_size.sh` | `cd android && ./gradlew :app:assembleRelease`；`stat -f '%z bytes' app/build/outputs/apk/release/app-release.apk`；`apkanalyzer apk summary <apk>` | APK ≤ 6291456 字节；侧载安装可用 | APK 字节数、`apkanalyzer` 输出 |

M0 细则（其余阶段按上表执行）：

1. `sdkmanager "platforms;android-37"`：本机 `platforms/` 目前只有 `android-23` / `android-35`，不装必失败。
2. 真机基线（`PLAN.md` §4.4）：`adb shell getprop ro.build.version.sdk`（预期 37）、`ro.vivo.os.version`、`wm size` / `wm density`，输出存 `tools/fixtures/device-baseline.txt`。
3. `get_token.py`：常量集中在文件顶部；服务密码只从 `getpass` 或环境变量读取；写 `token_v2.json`（`chmod 600`）并 `print` 同一份 JSON。
4. fixtures 脱敏：手机号、token、姓名、任何账号标识替换为占位符，才可入库。
5. `ShiftTest` / `TimestampTest` 断言见 9.1 中 `parser`/`core` 同族用例；`TimestampTest` 必须用非 CN 时区构造 `Instant`，断言输出仍是 `+08:00` 的 `yyyyMMddHHmm00`。

---

## 11. 风险与回滚（施工视角）

| # | 风险 | 症状 | 处理 / 回滚 |
|---|---|---|---|
| 1 | `platforms;android-37` 缺失 | `Failed to find target with hash string 'android-37'` | M0 第一条命令安装；装不上则暂用 `compileSdk 35` 做 M1 编译验证，但**不得**当成验收（`targetSdk` 必须 37） |
| 2 | AGP 与 Gradle 版本不兼容 | `compileSdk 37 requires AGP ≥ X` / `Unsupported Gradle version` | 已定型为 **AGP 9.5.3 + Gradle 9.8.0**，统一走 `gw`（SDK/JDK/依赖/发行版都在 android-toolchain）；再升级先跑 §1.8 的回归命令 |
| 3 | R8 裁剪 `kotlinx.serialization` | 真 release 启动时 `SerializationException` / `serializer not found` | **R8 证据只认 `:app:assembleRelease`**：AGP 9 下 `releaseLike` 的 `isDebuggable = true` 会关闭 R8（构建期已有 `DEBUGGABLE_AND_MINIFIED_ENABLED` 警告），因此 `releaseLike` 只作 N6 的 `RAW_CACHE_ENABLED`/`BuildConfig` 与可 `run-as` 取证，**不得**拿它证明序列化存活；keep 规则按 §1.6 |
| 4 | Glance 与 Compose 版本冲突 | `Duplicate class` / `NoSuchMethodError: provideContent` | 把 `glance` 退到与 `composeBom` 同批发布的稳定版；必要时把小组件整体降级为 `RemoteViews` 版本（只改 `widget/`，不动调度层） |
| 5 | `goAsync` 超预算 | `ANR in BroadcastReceiver` / `BroadcastQueue: timeout` | receiver 内只做「入队 + 重排」，任何网络逻辑下沉到 Worker；`RECEIVER_BUDGET_MS` 兜底重排保证链不断 |
| 6 | DataStore 主线程 I/O | `StrictMode` 违规、启动卡顿 | 所有读写都 `withContext(Dispatchers.IO)`；`Application` 用 `scope.launch`，禁止 `runBlocking` |
| 7 | `releaseLike` 签名 | `INSTALL_FAILED_...` / 无法安装 | `releaseLike` 固定 `signingConfig = signingConfigs.getByName("debug")` + `isDebuggable = true`，只用于取证；真 release 才用 `KEYSTORE_PATH` / `KEYSTORE_PASSWORD` |
| 8 | 非精确 alarm 被延后 | 15 分钟退化为小时级 | 不把准点当门禁；`nextAlarmAt` 允许提前/延后，只断言「非空、与 `dumpsys alarm` 对应、无重复/断链」 |
| 9 | Keystore 密文失效 | `AEADBadTagException` | `AuthStore.read()` 清凭据 + 标记重导入；`allowBackup=false` + `data_extraction_rules` 从源头避免迁移密文 |
| 10 | 体积超限 | `stat` 字节数 > 6291456 | 按 `PLAN.md` §16.2 顺序：`apkanalyzer files list` 定位 → 资源裁剪只留 `zh` → `android.enableR8.fullMode=true` |

回滚策略：本文所有改动都在新建文件内，回滚 = 删除对应文件；`PLAN.md` 与 `AGENTS.md` 始终只读。M2 起每次改动前先 `git status --short` 确认工作区只含预期文件。

---

## 附录 A `tools/pb_state.py`（全文）

```python
#!/usr/bin/env python3
"""解析 DataStore Preferences 的 .preferences_pb，输出 JSON。

纯标准库，Python 3.9 兼容（不使用 match / X | None / tomllib）。
用法：
    python3 tools/pb_state.py <文件或目录>
    python3 tools/pb_state.py /tmp --file schedule
    python3 tools/pb_state.py /tmp --field lastAttemptAt
"""

import base64
import json
import os
import struct
import sys

WIRE_VARINT = 0
WIRE_FIXED64 = 1
WIRE_LEN = 2
WIRE_FIXED32 = 5

VALUE_BOOL = 1
VALUE_FLOAT = 2
VALUE_INT32 = 3
VALUE_INT64 = 4
VALUE_STRING = 5
VALUE_STRING_SET = 6
VALUE_DOUBLE = 7
VALUE_BYTES = 8

SUFFIX = ".preferences_pb"


def read_varint(buf, pos):
    result = 0
    shift = 0
    while True:
        if pos >= len(buf):
            raise ValueError("varint 越界")
        byte = buf[pos]
        pos += 1
        result |= (byte & 0x7F) << shift
        if not byte & 0x80:
            return result, pos
        shift += 7
        if shift > 70:
            raise ValueError("varint 过长")


def as_signed(value, bits):
    if value >= 1 << (bits - 1):
        return value - (1 << bits)
    return value


def read_fields(buf):
    """解析一段 protobuf 字节流，返回 [(field_no, wire_type, raw)]。"""
    fields = []
    pos = 0
    while pos < len(buf):
        key, pos = read_varint(buf, pos)
        field_no = key >> 3
        wire = key & 0x07
        if wire == WIRE_VARINT:
            value, pos = read_varint(buf, pos)
        elif wire == WIRE_FIXED64:
            value = buf[pos:pos + 8]
            pos += 8
        elif wire == WIRE_LEN:
            length, pos = read_varint(buf, pos)
            value = buf[pos:pos + length]
            pos += length
        elif wire == WIRE_FIXED32:
            value = buf[pos:pos + 4]
            pos += 4
        else:
            raise ValueError("不支持的 wire type: %d" % wire)
        fields.append((field_no, wire, value))
    return fields


def decode_value(buf):
    """PreferencesProto.Value 的 oneof 解析。"""
    for field_no, wire, raw in read_fields(buf):
        if field_no == VALUE_BOOL and wire == WIRE_VARINT:
            return bool(raw)
        if field_no == VALUE_FLOAT and wire == WIRE_FIXED32:
            return struct.unpack("<f", raw)[0]
        if field_no == VALUE_INT32 and wire == WIRE_VARINT:
            return as_signed(raw, 32)
        if field_no == VALUE_INT64 and wire == WIRE_VARINT:
            return as_signed(raw, 64)
        if field_no == VALUE_STRING and wire == WIRE_LEN:
            return raw.decode("utf-8", "replace")
        if field_no == VALUE_STRING_SET and wire == WIRE_LEN:
            return [item.decode("utf-8", "replace") for no, w, item in read_fields(raw) if no == 1 and w == WIRE_LEN]
        if field_no == VALUE_DOUBLE and wire == WIRE_FIXED64:
            return struct.unpack("<d", raw)[0]
        if field_no == VALUE_BYTES and wire == WIRE_LEN:
            return base64.b64encode(raw).decode("ascii")
    return None


def is_entry(buf):
    """判断一段字节流是否是 PreferenceMap 的 entry（key + Value）。"""
    try:
        fields = read_fields(buf)
    except ValueError:
        return False
    if len(fields) < 2:
        return False
    has_key = any(no == 1 and w == WIRE_LEN for no, w, _ in fields)
    has_value = any(no == 2 and w == WIRE_LEN for no, w, _ in fields)
    return has_key and has_value


def parse_preference_map(buf):
    result = {}
    for field_no, wire, raw in read_fields(buf):
        if field_no != 1 or wire != WIRE_LEN:
            continue
        if not is_entry(raw):
            continue
        key = None
        value = None
        for no, w, sub in read_fields(raw):
            if no == 1 and w == WIRE_LEN:
                key = sub.decode("utf-8", "replace")
            elif no == 2 and w == WIRE_LEN:
                value = decode_value(sub)
        if key is not None:
            result[key] = value
    return result


def load_file(path):
    with open(path, "rb") as handle:
        data = handle.read()
    if not data:
        return {}
    fields = read_fields(data)
    only_entries = all(no == 1 and w == WIRE_LEN for no, w, _ in fields)
    if only_entries and all(is_entry(raw) for _, _, raw in fields):
        return parse_preference_map(data)
    # 兼容外层多包一层的写出方式：{ 1: PreferenceMap }
    if len(fields) == 1 and fields[0][1] == WIRE_LEN and not is_entry(fields[0][2]):
        return parse_preference_map(fields[0][2])
    return parse_preference_map(data)


def collect_paths(target):
    if os.path.isdir(target):
        names = sorted(os.listdir(target))
        return [os.path.join(target, name) for name in names if name.endswith(SUFFIX)]
    return [target]


def main(argv):
    target = None
    only_file = None
    only_field = None
    index = 1
    while index < len(argv):
        arg = argv[index]
        if arg == "--file":
            index += 1
            if index >= len(argv):
                print("--file 需要一个值", file=sys.stderr)
                return 2
            only_file = argv[index]
        elif arg == "--field":
            index += 1
            if index >= len(argv):
                print("--field 需要一个值", file=sys.stderr)
                return 2
            only_field = argv[index]
        elif arg in ("-h", "--help"):
            print(__doc__.strip())
            return 0
        else:
            target = arg
        index += 1

    if target is None:
        print("用法: python3 tools/pb_state.py <文件或目录> [--file NAME] [--field KEY]", file=sys.stderr)
        return 2

    output = {}
    for path in collect_paths(target):
        name = os.path.basename(path)
        if name.endswith(SUFFIX):
            name = name[: -len(SUFFIX)]
        if only_file is not None and name != only_file:
            continue
        try:
            output[name] = load_file(path)
        except (ValueError, OSError) as error:
            output[name] = {"_error": str(error)}

    if only_field is not None:
        for name in sorted(output):
            values = output[name]
            if isinstance(values, dict) and only_field in values:
                print("%s.%s = %s" % (name, only_field, json.dumps(values[only_field], ensure_ascii=False)))
        return 0

    print(json.dumps(output, ensure_ascii=False, indent=2, sort_keys=True))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
```

## 附录 B 关键常量对照表

| 常量 | 值 | 出处 / 用途 |
|---|---|---|
| `DEBOUNCE` | 30 s | 全触发源 30 秒防抖锚点 `lastAttemptAt`（§5.1） |
| `SCHEDULED_SKEW` | 5 s | `TOO_SOON` 判定 `now < lastSuccessAt + baseInterval - 5 s`（§5.1、N11） |
| `MIN_ALARM_LEAD` | 30 s | `nextAlarmCandidate` 末尾 `maxOf(候选, now + 30 s)`（§5.2、N11） |
| `SNAPSHOT_LIMIT` | 31 条 | `daily.preferences_pb` 环形缓冲上限 |
| `SNAPSHOT_MIN_GAP` / `SNAPSHOT_MAX_GAP` | 18 h / 30 h | 快照日差窗口（§3.6） |
| `TREND_REQUIRED_SNAPSHOTS` | 4 条（3 个日差） | 趋势提示最小样本 |
| `TREND_FACTOR` | 1.5× | 3 天都 > 1.5 × 日均可用才提示 |
| `PLAN_CHANGE_BALANCE_KB` | 1024 KB | 套餐变更判定的余额上升噪声门限 |
| `PLAN_CHANGE_RATIO` | 5% | 派生总量变化阈值（`previousTotal ≤ 0` 时跳过） |
| 退避 | 1× / 2× / 4× | `failStreak` 1 / 2 / ≥3，上限 4× `baseInterval` |
| `APK_LIMIT_BYTES` | 6291456（6 × 1024 × 1024） | M7 体积门禁 |
| `RECEIVER_BUDGET_MS` | 10 000 ms | `goAsync` 协程预算 |
| `ALARM_REQUEST_CODE` / `NOTIFICATION_ID` | 1001 / 1001 | PendingIntent 覆盖旧 alarm；通知单条 |

## 附录 C 包名、标识与敏感信息

| 项 | 值 / 规则 |
|---|---|
| `namespace` | `com.keke.telecomflow` |
| `applicationId` | `com.keke.telecomflow` |
| 源码根 | `android/app/src/main/java/com/keke/telecomflow/` |
| 4 个 DataStore 文件 | `files/datastore/{auth,schedule,flow,daily}.preferences_pb` |
| `KEYSTORE_PATH` / `KEYSTORE_PASSWORD` | 仅 M7 真 release 签名使用；从环境变量读取，禁止写入仓库；`*.jks` / `keystore.properties` 已在 `.gitignore` |
| 服务密码 | 只从环境变量或 `getpass` 读取；禁止命令行参数、日志、shell history、仓库文件 |
| `token_v2.json` | `chmod 600`，所在目录进 `.gitignore`；导入后建议手动删除 |
| `tools/.env` | 服务密码等本地变量，`chmod 600`，`.gitignore` |
| fixtures | 入库前脱敏：手机号、token、姓名、账号标识全部占位符化 |
