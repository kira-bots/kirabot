pluginManagement {
    includeBuild("build-logic")
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        maven {
            name = "mavenCentralGoogleMirror"
            url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        maven {
            name = "mavenCentralGoogleMirror"
            url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
        maven {
            name = "kiraBrowserKitGitHubPackages"
            url = uri("https://maven.pkg.github.com/kira-bots/kira-browser-kit")
            credentials {
                username = providers.environmentVariable("GITHUB_ACTOR")
                    .orElse(providers.gradleProperty("gpr.user"))
                    .orElse("kira-bots")
                    .get()
                password = providers.environmentVariable("GITHUB_TOKEN")
                    .orElse(providers.gradleProperty("gpr.key"))
                    .orElse("")
                    .get()
            }
            content {
                includeGroup("dev.kira.browser")
            }
        }
        maven {
            name = "kiraLlmKitGitHubPackages"
            url = uri("https://maven.pkg.github.com/kira-bots/kira-llm-kit")
            credentials {
                username = providers.environmentVariable("GITHUB_ACTOR")
                    .orElse(providers.gradleProperty("gpr.user"))
                    .orElse("kira-bots")
                    .get()
                password = providers.environmentVariable("GITHUB_TOKEN")
                    .orElse(providers.gradleProperty("gpr.key"))
                    .orElse("")
                    .get()
            }
            content {
                includeGroup("dev.kira.llm")
            }
        }
        maven {
            name = "kiraSecurityKitGitHubPackages"
            url = uri("https://maven.pkg.github.com/kira-bots/kira-security-kit")
            credentials {
                username = providers.environmentVariable("GITHUB_ACTOR")
                    .orElse(providers.gradleProperty("gpr.user"))
                    .orElse("kira-bots")
                    .get()
                password = providers.environmentVariable("GITHUB_TOKEN")
                    .orElse(providers.gradleProperty("gpr.key"))
                    .orElse("")
                    .get()
            }
            content {
                includeGroup("dev.kira.security")
            }
        }
        maven {
            name = "kiraMcpKitGitHubPackages"
            url = uri("https://maven.pkg.github.com/kira-bots/kira-mcp-kit")
            credentials {
                username = providers.environmentVariable("GITHUB_ACTOR")
                    .orElse(providers.gradleProperty("gpr.user"))
                    .orElse("kira-bots")
                    .get()
                password = providers.environmentVariable("GITHUB_TOKEN")
                    .orElse(providers.gradleProperty("gpr.key"))
                    .orElse("")
                    .get()
            }
            content {
                includeGroup("dev.kira.mcp")
            }
        }
        maven {
            name = "kiraAgentCoreGitHubPackages"
            url = uri("https://maven.pkg.github.com/kira-bots/kira-agent-core")
            credentials {
                username = providers.environmentVariable("GITHUB_ACTOR")
                    .orElse(providers.gradleProperty("gpr.user"))
                    .orElse("kira-bots")
                    .get()
                password = providers.environmentVariable("GITHUB_TOKEN")
                    .orElse(providers.gradleProperty("gpr.key"))
                    .orElse("")
                    .get()
            }
            content {
                includeGroup("dev.kira.agent")
            }
        }
        maven {
            name = "kiraUiKitGitHubPackages"
            url = uri("https://maven.pkg.github.com/kira-bots/kira-ui-kit")
            credentials {
                username = providers.environmentVariable("GITHUB_ACTOR")
                    .orElse(providers.gradleProperty("gpr.user"))
                    .orElse("kira-bots")
                    .get()
                password = providers.environmentVariable("GITHUB_TOKEN")
                    .orElse(providers.gradleProperty("gpr.key"))
                    .orElse("")
                    .get()
            }
            content {
                includeGroup("dev.kira.ui")
            }
        }
    }
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "kira"

// Module layout and dependency rules: docs/production-plan/phase-1-architecture.md §2 and CONTRIBUTING.md.
include(":core:model")
include(":core:common")
include(":core:database")
include(":core:net")
include(":core:logging")
include(":core:testing")
include(":domain:conversations")
include(":domain:orchestrator")
include(":domain:tools")
include(":domain:memory")
include(":domain:providers")
include(":domain:voice")
include(":domain:t3")
include(":domain:mcp")
include(":domain:notifications")
include(":domain:backup")
include(":domain:usage")
include(":integrations:t3code")
include(":integrations:daemon-client")
include(":platform:audio")
include(":platform:notifications")
include(":platform:calendar")
include(":platform:background")
include(":platform:share-in")
include(":platform:pdf")
include(":ui:designsystem")
include(":ui:feature-onboarding")
include(":ui:feature-chat")
include(":ui:feature-search")
include(":ui:feature-voice")
include(":ui:feature-machines")
include(":ui:feature-inbox")
include(":ui:feature-memory")
include(":ui:feature-settings")
include(":ui:feature-mcp")
include(":testing:fixtures")
include(":app:shared")
include(":app:android")
include(":app:desktop")
