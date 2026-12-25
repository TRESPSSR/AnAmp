// SPDX-License-Identifier: GPL-3.0-or-later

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
        mavenCentral()
        maven("https://jitpack.io") {
            content { includeGroup("com.github.TeamNewPipe") }
        }
        // the walkit engine library, built from its own repository and kept in app/libs (see the README there)
        maven {
            url = uri("app/libs/m2")
            content { includeGroup("nl.mattix.walkit") }
        }
    }
}

rootProject.name = "alpaca"
include(":app")
include(":core:dsp")
include(":core:plugin")
include(":core:model")
include(":core:playback")
include(":core:player")
include(":core:skinplayer")
include(":core:packapi")
include(":core:network")
include(":core:remotewindow")
include(":core:shared")
include(":backend:media3")
include(":backend:pack")
include(":pack:common")
include(":visualizer:core")
include(":visualizer:projectm")
include(":visualizer:avs")
include(":androidauto")
include(":mobile-shared-ui")
project(":mobile-shared-ui").projectDir = file("../../mobile/shared-ui")
