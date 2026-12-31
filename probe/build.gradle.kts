// :probe 是探针 App: 对每个"待验证"的数据来源做一次真实调用，把结果显示出来并存成文件。
// 只在开发时用来摸清系统接口的行为，不发布，不进正式版。
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "io.github.handsomevictor.accessmonitor.probe"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        // 包名和正式 App 同前缀，docs/DATA_SOURCES.md 的白名单只允许对这个前缀的包做安装和授权。
        applicationId = "io.github.handsomevictor.accessmonitor.probe"
        minSdk = 34
        targetSdk = 37
        versionCode = 1
        versionName = "0.0.1"
        androidResources.localeFilters += listOf("en", "zh-rCN")
    }

    buildTypes {
        release {
            // 探针 App 没有发布版。平时用调试版（调试版才能用 run-as 取回结果文件）。
            isMinifyEnabled = false
        }
        // 和调试版完全一样，只是关掉"可调试"。用来在模拟器上验证:
        // 隐藏接口的限制对"不可调试"的 App（正式版就是这样）是不是同样放行。
        // 它用临时调试密钥签名，只装在模拟器上，结果靠模拟器的 root 权限取回。
        create("nodebug") {
            initWith(getByName("debug"))
            isDebuggable = false
            matchingFallbacks += "debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    lint {
        abortOnError = true
        warningsAsErrors = true
        checkReleaseBuilds = false
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
    }
}

dependencies {
    // VPN 探针用 :core 里正式的包解析、改写、会话表、DNS 和 SNI 的代码，验证的才是正式代码要走的路。
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
}
