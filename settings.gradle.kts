pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
rootProject.name = "coding-sachet-app"
include(":core")
if (!providers.gradleProperty("coreOnly").isPresent) include(":app")
