plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

/** 版本和发布地址写进代码里，来源只有 gradle.properties。 */
val about = tasks.register("about") {
    val values = listOf("version", "releases", "releaseKey").associateWith { providers.gradleProperty("app.$it").get() }
    val out = layout.buildDirectory.dir("generated/about")
    inputs.property("values", values)
    outputs.dir(out)
    doLast {
        out.get().file("Build.kt").asFile.writeText(
            "package app.freeferry.core\n\nobject Build {\n" + values.entries.joinToString("") { (name, value) -> "    const val $name = \"$value\"\n" } + "}\n",
        )
    }
}

kotlin {
    android {
        namespace = "app.freeferry.common"
        compileSdk { version = release(37) { minorApiLevel = 2 } }
        minSdk = 26
        androidResources { enable = true }
    }
    jvm { compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 } }
    sourceSets {
        commonMain.get().kotlin.srcDir(about)
        commonMain.dependencies {
            api("org.jetbrains.compose.ui:ui:1.13.0")
            api("org.jetbrains.compose.foundation:foundation:1.13.0")
            api("org.jetbrains.compose.components:components-resources:1.13.0")
            api("org.jetbrains.androidx.navigationevent:navigationevent-compose:1.1.0")
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
            implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.9.1")
        }
        // 安卓和电脑共用的后端，能用 java.*，不能碰 android.*
        val deviceMain = create("deviceMain") { dependsOn(commonMain.get()) }
        androidMain.get().dependsOn(deviceMain)
        jvmMain.get().dependsOn(deviceMain)
        androidMain.dependencies {
            api("androidx.activity:activity-compose:1.13.1")
            implementation(project(":kernel"))
            implementation("com.google.zxing:core:3.6.0")
        }
        jvmMain.dependencies { implementation("org.json:json:20261213") }
        commonTest.dependencies { implementation(kotlin("test")) }
        jvmTest.dependencies {
            implementation("org.jetbrains.compose.desktop:desktop-jvm-macos-arm64:1.13.0")
            implementation("com.google.zxing:core:3.6.0")
        }
    }
}

/** 不用手机就能看界面：gradle :common:shots --args="输出目录 [只画这些开头的]" */
tasks.register<JavaExec>("shots") {
    val test = kotlin.jvm().compilations["test"]
    classpath(test.output.allOutputs, test.runtimeDependencyFiles)
    mainClass = "app.freeferry.ui.ShotsKt"
}

compose.resources { packageOfResClass = "app.freeferry.res" }
