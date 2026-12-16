pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven { url = uri("https://maven.aliyun.com/repository/public") }
        mavenCentral()
        maven { url = uri("https://chaquo.com/maven") }
        maven { url = uri("https://api.xposed.info/") }
    }
}

rootProject.name = "ZZZOneDragonAndroid"
include(":app")
include(":device-service")
