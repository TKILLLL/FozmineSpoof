pluginManagement {
    repositories {
        gradlePluginPortal()
        maven("https://repo.papermc.io/repository/maven-public/")
        mavenCentral()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "FozmineSpoof"

include("fozminespoof-api")
include("fozminespoof-core")
include("fozminespoof-v1_19_4")
include("fozminespoof-v1_20_1")
include("fozminespoof-v1_20_2")
include("fozminespoof-v1_20_4")
include("fozminespoof-v1_20_6")
include("fozminespoof-v1_21_1")
include("fozminespoof-v1_21_3")
include("fozminespoof-v1_21_4")
include("fozminespoof-v1_21_5")
include("fozminespoof-v1_21_8")
include("fozminespoof-v1_21_10")
include("fozminespoof-v1_21_11")
include("fozminespoof-v26_1_1")
include("fozminespoof-v26_2")
include("fozminespoof-v26_3")
