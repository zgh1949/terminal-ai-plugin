plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "1.9.20"
    id("org.jetbrains.intellij.platform") version "2.1.0"
}

group = "com.terminalai"
version = "0.0.8"

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        intellijIdeaCommunity("2024.2")
        instrumentationTools()
    }
}

intellijPlatform {
    pluginConfiguration {
        name.set("OpenOpencode")
        ideaVersion {
            sinceBuild.set("242")
            untilBuild.set(provider { null })
        }
    }
    // 发布到 JetBrains 插件市场（token 从环境变量读取）
    publishing {
        token.set(System.getenv("JETBRAINS_MARKETPLACE_TOKEN"))
        channels.set(listOf("default"))
    }
    // 插件签名（市场强制要求，证书从环境变量读取）
    signing {
        certificateChain.set(System.getenv("CERTIFICATE_CHAIN"))
        privateKey.set(System.getenv("PRIVATE_KEY"))
        password.set(System.getenv("PRIVATE_KEY_PASSWORD"))
    }
}

tasks {
    withType<JavaCompile> {
        sourceCompatibility = "17"
        targetCompatibility = "17"
    }
    withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
        kotlinOptions.jvmTarget = "17"
    }
}

// 修复：非 JetBrains JDK（如 Microsoft OpenJDK）缺少 instrumentCode 所需的 Packages 目录，
// 否则会报 "<JDK_HOME>\Packages does not exist"（见 JetBrains/intellij-platform-plugin-template#484）。
tasks.withType<org.jetbrains.intellij.platform.gradle.tasks.InstrumentCodeTask> {
    doFirst {
        val packagesDir = File(System.getProperty("java.home"), "Packages")
        if (!packagesDir.exists()) {
            packagesDir.mkdirs()
        }
    }
}
