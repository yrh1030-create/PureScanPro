pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
        // 国内镜像兜底（注意：阿里云的 google 镜像对未收录的构件会返回 502，导致 Gradle 中断查找，所以不使用）
        maven("https://maven.aliyun.com/repository/public")
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://maven.aliyun.com/repository/public")
    }
}

rootProject.name = "PureScanPro"
include(":app")
