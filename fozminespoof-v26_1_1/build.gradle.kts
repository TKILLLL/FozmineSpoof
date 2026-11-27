plugins {
    java
    id("io.papermc.paperweight.userdev")
}

dependencies {
    compileOnly(project(":fozminespoof-api"))

    paperweight.paperDevBundle("26.1.1.build.+")
}

paperweight {
    reobfArtifactConfiguration = io.papermc.paperweight.userdev.ReobfArtifactConfiguration.MOJANG_PRODUCTION
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

configurations.consumable("mojangJar")

artifacts {
    add("mojangJar", tasks.jar)
}

tasks {
    reobfJar {
        enabled = false
    }

    compileJava {
        options.encoding = "UTF-8"
        options.release.set(25)
    }
}