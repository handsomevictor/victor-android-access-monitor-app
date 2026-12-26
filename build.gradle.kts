plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.roborazzi) apply false
    alias(libs.plugins.kover) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room) apply false
}

// 仓库内的"家目录"。测试进程里有些库（比如 Robolectric）会往 user.home 下载东西，
// 把它指到仓库内，就不会写到仓库外。
val inRepoHome: String = rootProject.layout.projectDirectory.dir(".android-home/home").asFile.absolutePath

// property test 每条性质跑多少次。quick 档 100，extensive 档 10000，由 scripts/test.sh 传入。
val propIterations: String = providers.gradleProperty("prop.iterations").orElse("100").get()

subprojects {
    // Kotlin 的编译警告一律当成错误。连同 Android Lint，这是本项目的代码静态检查（T-LINT）。
    // detekt 暂不启用: 它的稳定版（1.23.8）在 JDK 25 上直接报错，跑不了。
    tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask<*>>().configureEach {
        compilerOptions.allWarningsAsErrors.set(true)
    }

    tasks.withType<Test>().configureEach {
        systemProperty("user.home", inRepoHome)
        systemProperty("prop.iterations", propIterations)
        testLogging {
            events("failed")
            showStandardStreams = false
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
}
