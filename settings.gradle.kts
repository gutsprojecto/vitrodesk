pluginManagement {
  repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories { google(); mavenCentral() }
}
rootProject.name = "VitroDesk"
include(":app")
for (name in listOf("termix-pipe", "termix-ssh", "termix-terminal", "termix-display")) {
  include(":$name")
  project(":$name").projectDir = file("modules/$name/android")
}
