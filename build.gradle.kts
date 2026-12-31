plugins {
    id("com.android.application") version "9.5.3" apply false
    id("com.android.kotlin.multiplatform.library") version "9.5.3" apply false
    id("org.jetbrains.kotlin.multiplatform") version "2.4.21" apply false
    id("org.jetbrains.kotlin.jvm") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
    id("org.jetbrains.compose") version "1.13.0" apply false
}

// 想把编译产物放到别处，设环境变量 FREEFERRY_BUILD
System.getenv("FREEFERRY_BUILD")?.let { base ->
    allprojects { layout.buildDirectory = file("$base/${project.name}") }
}
