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
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Fluid"

include(":fluid-core-api")
include(":fluid-core-registry")
include(":fluid-core-permissions")
include(":fluid-core-events")
include(":fluid-core-settings")
include(":fluid-core-client")
include(":fluid-core-service")
include(":fluid-core-app")
include(":fluid-ai-catalog")
include(":fluid-ai-backend-api")
include(":fluid-ai-memory-manager")
include(":fluid-ai-llama-cpp")
include(":fluid-launcher-app")
include(":fluid-capture-app")
include(":fluid-keyboard-app")
include(":fluid-icon-rendering")
include(":sample-provider")
include(":sample-client")
