// :app 是最终装到手机上的 App: 界面、导航、依赖组装。Kotlin 由 AGP 内置支持。
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
}

// 版本号只写在这一处（见 docs/RELEASE.md 的"版本号"）。发布的 git tag 是 v 加上它，CHANGELOG.md 里要有它的一段。
// scripts/release_meta.py 按这一行的写法读它，改写法要同时改那个脚本。
val appVersionName = "0.1.0"

// versionCode = 主 × 10000 + 次 × 100 + 修订。次版本和修订号最大 99，这样它和版本号一一对应、大小顺序一致
// （和 :core 的 AppVersion 是同一个算法；:app 的 AppVersionTest 核对两边算出来的一样）。
val appVersionCode: Int = run {
    val parts = Regex("""(\d{1,5})\.(\d{1,2})\.(\d{1,2})""").matchEntire(appVersionName)?.destructured
        ?: error("版本号要写成 主.次.修订，次版本和修订号最多两位: $appVersionName")
    val (major, minor, patch) = parts
    major.toInt() * 10_000 + minor.toInt() * 100 + patch.toInt()
}

android {
    namespace = "io.github.handsomevictor.accessmonitor"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "io.github.handsomevictor.accessmonitor"
        minSdk = 34
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // 界面只有英文和简体中文。
        androidResources.localeFilters += listOf("en", "zh-rCN")
    }

    buildTypes {
        debug {
            // 调试版的包名带 .debug，可以和正式版同时装在手机上。
            // 签名用构建工具在 .android-home/ 自动生成的临时调试密钥，这里不写任何密钥或口令。
            applicationIdSuffix = ".debug"
        }
        release {
            // 这里不配置签名。正式版只在 GitHub Actions 里签名（见 docs/RELEASE.md）。
            // 本地构建出来的发布版是没签名的，只用来检查清单、大小和 R8。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // 下面两种只给性能基准用（见 docs/TESTING.md 的"性能"一节），不发布。
        // 都用构建工具在 .android-home/ 自动生成的临时调试密钥签名（发布版在本地不签名，装不上），这里不写任何密钥或口令。
        // 包名带后缀，和正式版、调试版互不影响；清单里多一行"允许 shell 采集性能数据"（src/benchmark/AndroidManifest.xml）。
        create("benchmark") {
            // 和发布版一模一样（R8、资源压缩、Baseline Profile），测出来的才算数。
            initWith(getByName("release"))
            applicationIdSuffix = ".benchmark"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
        create("profile") {
            // 生成 Baseline Profile 用: 不混淆，这样记下来的类名和方法名是源码里的名字。
            initWith(getByName("release"))
            applicationIdSuffix = ".profile"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }

    sourceSets {
        // 两种基准用的构建共用一份清单补充。
        getByName("profile") {
            manifest.srcFile("src/benchmark/AndroidManifest.xml")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    lint {
        // 检查 T-LINT: Lint 的 error 和 warning 都让构建失败。
        abortOnError = true
        warningsAsErrors = true
        checkReleaseBuilds = false
        // 这三项只是提示"有更新的版本"。升级是有意安排的事，不让它随时打断构建。
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
    }
}

// Compose 编译器的稳定性报告（docs/DESIGN.md: 每个页面都要查一次，不稳定的参数要修掉）。
// 平时不生成（会让每次编译多写一批文件）。要看的时候用 scripts/compose-stability.sh，它带上 -Pcompose.reports=true。
composeCompiler {
    // 别的模块里哪些类型算"稳定"（见文件里的说明）。
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose-stability.conf"))
}
if (providers.gradleProperty("compose.reports").orNull == "true") {
    composeCompiler {
        reportsDestination.set(layout.buildDirectory.dir("compose-reports"))
        metricsDestination.set(layout.buildDirectory.dir("compose-reports"))
    }
}

roborazzi {
    // 截图测试的基准图放在源码目录里，提交进仓库。
    outputDir.set(file("src/test/screenshots"))
}

// ScreenshotCoverageTest 直接读基准图目录里的文件名。把这个目录登记成测试任务的输入:
// 不登记的话，只增删了基准图而代码没变时，构建工具会认为"没变化"，跳过测试。
tasks.withType<Test>().configureEach {
    inputs.dir(layout.projectDirectory.dir("src/test/screenshots"))
        .withPropertyName("screenshotBaselines")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

dependencies {
    implementation(project(":core"))
    implementation(project(":data"))
    implementation(project(":capture"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.coil.compose.core)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    // 电脑上跑的测试（JUnit 4 + Robolectric + Roborazzi 截图）
    testImplementation(libs.junit4)
    // 只给测试用: 有的测试要直接往数据库里放一条旧记录、数一数行数。正式代码只通过 :data 用数据库，看不到 Room。
    testImplementation(libs.androidx.room.runtime)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)

    // 模拟器或手机上跑的测试
    androidTestImplementation(libs.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
