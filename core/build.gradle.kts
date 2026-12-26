import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// :core 是纯 Kotlin（JVM）模块。这里绝不能加 Android 插件，也不能依赖 android.* 。
// 这样它的测试都能在电脑上跑，不需要手机或模拟器。（检查 T-PURE）
plugins {
    alias(libs.plugins.kotlin.jvm)
    // 测试覆盖率。只在电脑上跑测试时用，不进 App。
    alias(libs.plugins.kover)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.kotest.property)
    testImplementation(libs.kotlinx.coroutines.core)
}

tasks.test {
    useJUnitPlatform()
}

// :core 的行覆盖率不低于 90%。检查: scripts/gw :core:koverVerify
kover {
    reports {
        verify {
            rule {
                minBound(90)
            }
        }
    }
}
