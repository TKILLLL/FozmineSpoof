plugins {
    java
    id("io.papermc.paperweight.userdev")
}

dependencies {
    compileOnly(project(":fozminespoof-api"))

    paperweight.paperDevBundle("1.21.10-R0.1-SNAPSHOT")
}

tasks {
    assemble {
        dependsOn("reobfJar")
    }

    compileJava {
        options.encoding = "UTF-8"
        options.release.set(21)
    }
}
