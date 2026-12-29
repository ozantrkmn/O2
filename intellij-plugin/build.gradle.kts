import java.io.File

plugins {
    id("java")
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = providers.gradleProperty("pluginGroup").get()
version = providers.gradleProperty("pluginVersion").get()

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        val localIdeaPath = providers.gradleProperty("ideaLocalPath").orNull
            ?: System.getenv("IDEA_LOCAL_PATH")
            ?: listOf(
                "${System.getenv("LOCALAPPDATA")}/Programs/IntelliJ IDEA 2026.3.2",
                "${System.getenv("LOCALAPPDATA")}/Programs/IntelliJ IDEA 2026.2.3",
                "${System.getenv("LOCALAPPDATA")}/Programs/IntelliJ IDEA Ultimate"
            ).firstOrNull { File(it, "product-info.json").exists() }

        if (localIdeaPath != null && File(localIdeaPath, "product-info.json").exists()) {
            local(localIdeaPath)
        } else {
            intellijIdea(providers.gradleProperty("platformVersion").get())
        }
    }

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

tasks {
    withType<JavaCompile> {
        options.release.set(25)
        options.encoding = "UTF-8"
    }

    test {
        useJUnitPlatform()
    }
}

intellijPlatform {
    pluginConfiguration {
        id = "com.o2.coding-agent"
        name = "O2"
        version = providers.gradleProperty("pluginVersion")

        description = """
            O2 — Standalone agentic coding assistant for IntelliJ IDEA 2026.3+ powered by OpenAI-compatible models.
            <ul>
                <li>Dedicated <b>O2</b> sidebar Tool Window with its own exclusive icon (independent of JetBrains AI Chat / Agents).</li>
                <li>Autonomous multi-step coding tools: project search, file read/edit/write with fuzzy matching, and workspace command execution.</li>
                <li>Inline approval controls with native IntelliJ side-by-side <b>View Diff</b>, live model switching, active editor attachment, and secure <code>PasswordSafe</code> API key storage.</li>
            </ul>
        """.trimIndent()

        vendor {
            name = "O2"
        }

        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = provider { null }
        }
    }

    buildSearchableOptions = false
}
