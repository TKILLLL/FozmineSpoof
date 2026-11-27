plugins {
    java
    id("io.papermc.paperweight.userdev")
}

dependencies {
    compileOnly(project(":fozminespoof-api"))

    paperweight.paperDevBundle("1.20.4-R0.1-SNAPSHOT")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

tasks {
    assemble {
        dependsOn("reobfJar")
    }

    compileJava {
        options.encoding = "UTF-8"
        options.release.set(17)
    }
}
