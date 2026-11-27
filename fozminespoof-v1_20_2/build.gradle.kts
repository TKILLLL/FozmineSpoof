plugins {
    java
    id("io.papermc.paperweight.userdev")
}

dependencies {
    compileOnly(project(":fozminespoof-api"))

    paperweight.paperDevBundle("1.20.2-R0.1-SNAPSHOT")

    testImplementation(project(":fozminespoof-api"))
    testImplementation(platform("org.junit:junit-bom:5.10.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

tasks {
    assemble {
        dependsOn(reobfJar)
    }

    compileJava {
        options.encoding = "UTF-8"
        options.release.set(17)
    }

    test {
        useJUnitPlatform()
    }
}