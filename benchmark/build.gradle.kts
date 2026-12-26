// :benchmark 是性能基准: 启动、列表滑动、详情页的进出，以及生成 Baseline Profile。
// 它是一个单独的测试 App，装在设备上从外面操作被测的 App（:app 的 benchmark 或 profile 构建）。不进发布的 App。
// 运行一律用 scripts/bench（指定并核对设备），不用构建工具自带的设备任务: 它自己找设备，连不上时一个测试都不跑却报成功。
plugins {
    alias(libs.plugins.android.test)
}

android {
    namespace = "io.github.handsomevictor.accessmonitor.macrobenchmark"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        minSdk = 34
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        // 名字要和 :app 里被测的构建对上。测试 App 自己是可调试的，用临时调试密钥签名。
        create("benchmark") {
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
        create("profile") {
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    targetProjectPath = ":app"
    // 测试 App 在自己的进程里跑，从外面启动和操作被测的 App（Macrobenchmark 的要求）。
    experimentalProperties["android.experimental.self-instrumenting"] = true
}

androidComponents {
    // 只有 benchmark 和 profile 两种构建有意义。
    beforeVariants(selector().all()) { variant ->
        variant.enable = variant.buildType == "benchmark" || variant.buildType == "profile"
    }
}

dependencies {
    implementation(libs.junit4)
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.benchmark.macro.junit4)
    implementation(libs.androidx.test.uiautomator)
}
