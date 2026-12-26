pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    // 只允许这里列出的仓库。模块自己不能偷偷加别的下载源。
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "access-monitor"

include(":core")
include(":data")
include(":capture")
include(":app")
// 探针 App。只用调试版，不发布。
include(":probe")
include(":benchmark")
