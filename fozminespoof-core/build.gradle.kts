import org.apache.tools.ant.filters.ReplaceTokens

plugins {
    id("java-library")
    id("xyz.jpenilla.run-paper")
    id("com.gradleup.shadow")
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:1.19.4-R0.1-SNAPSHOT")
    compileOnly("net.luckperms:api:5.5")
    compileOnly("com.google.code.gson:gson:2.11.0")

    implementation("com.zaxxer:HikariCP:7.1.0") {
        exclude(group = "org.slf4j", module = "slf4j-api")
    }

    implementation(project(":fozminespoof-api"))

    // Legacy Spigot-mapped modules (1.19.4 - 1.21.11)
    runtimeOnly(project(path = ":fozminespoof-v1_19_4", configuration = "reobf"))
    runtimeOnly(project(path = ":fozminespoof-v1_20_1", configuration = "reobf"))
    runtimeOnly(project(path = ":fozminespoof-v1_20_2", configuration = "reobf"))
    runtimeOnly(project(path = ":fozminespoof-v1_20_4", configuration = "reobf"))
    runtimeOnly(project(path = ":fozminespoof-v1_20_6", configuration = "reobf"))
    runtimeOnly(project(path = ":fozminespoof-v1_21_1", configuration = "reobf"))
    runtimeOnly(project(path = ":fozminespoof-v1_21_3", configuration = "reobf"))
    runtimeOnly(project(path = ":fozminespoof-v1_21_4", configuration = "reobf"))
    runtimeOnly(project(path = ":fozminespoof-v1_21_5", configuration = "reobf"))
    runtimeOnly(project(path = ":fozminespoof-v1_21_8", configuration = "reobf"))
    runtimeOnly(project(path = ":fozminespoof-v1_21_10", configuration = "reobf"))
    runtimeOnly(project(path = ":fozminespoof-v1_21_11", configuration = "reobf"))

    // Modern 26.x Mojang-mapped modules (unobfuscated jar via explicit consumable configuration)
    runtimeOnly(project(path = ":fozminespoof-v26_1_1", configuration = "mojangJar"))
    runtimeOnly(project(path = ":fozminespoof-v26_2", configuration = "mojangJar"))
    runtimeOnly(project(path = ":fozminespoof-v26_3", configuration = "mojangJar"))

    testImplementation("io.papermc.paper:paper-api:1.19.4-R0.1-SNAPSHOT")
    testImplementation("com.google.code.gson:gson:2.11.0")
    testImplementation(platform("org.junit:junit-bom:5.10.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testRuntimeOnly("org.xerial:sqlite-jdbc:3.49.1.0")
    testImplementation("org.mockito:mockito-core:5.11.0")
    testImplementation("org.mockito:mockito-junit-jupiter:5.11.0")
}

tasks.test {
    useJUnitPlatform()
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(17))
}

tasks {
    compileJava {
        options.encoding = "UTF-8"
        options.release.set(17)
    }

    runServer {
        minecraftVersion("1.19.4")
        jvmArgs("-Xms2G", "-Xmx2G")
    }

    processResources {
        val props = mapOf("version" to project.version.toString())
        inputs.properties(props)

        filesMatching("plugin.yml") {
            filter<ReplaceTokens>("tokens" to props)
        }
    }

    jar {
        archiveClassifier.set("plain")
    }

    shadowJar {
        archiveClassifier.set("")
        configurations.set(listOf(project.configurations.runtimeClasspath.get()))
        relocate("com.zaxxer.hikari", "org.phantam.fozminespoofcore.libs.hikari")
        mergeServiceFiles()
    }

    assemble {
        dependsOn(shadowJar)
    }
}