// :capture 是抓包模块（本地 VPN）。整个 App 里只有这个模块可以有前台服务。
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.handsomevictor.accessmonitor.capture"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        minSdk = 34
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    lint {
        // 检查 T-LINT，和 :app 相同: error 和 warning 都让构建失败。
        abortOnError = true
        warningsAsErrors = true
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
    }
}

dependencies {
    // 对外的类型里有 :core 的（抓包的范围、合并后的记录），所以是 api。
    api(project(":core"))
    implementation(project(":data"))
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.ext.junit)
}
