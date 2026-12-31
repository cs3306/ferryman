import java.util.zip.ZipFile
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin { compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 } }
java { targetCompatibility = JavaVersion.VERSION_17 }

dependencies {
    implementation(project(":common"))
    compileOnly("org.jetbrains.runtime:jbr-api:1.9.0")
    implementation("org.jetbrains.compose.desktop:desktop-jvm-macos-arm64:1.13.0") { exclude("org.jetbrains.compose.material") }
}

val release = providers.gradleProperty("app.version").get()
// 常驻后台，内存尽量还给系统
val options = arrayOf(
    "-Xms24m", "-Xmn12m", "-Xmx192m", "-XX:+UseSerialGC", "-XX:MinHeapFreeRatio=10", "-XX:MaxHeapFreeRatio=25",
    "-Dskiko.gpu.resourceCacheLimit=67108864", "-Dskiko.buffering=DOUBLE", "--enable-native-access=ALL-UNNAMED",
)

compose.desktop.application {
    mainClass = "app.freeferry.desktop.MainKt"
    // 打进应用里的 Java 运行环境，设 FREEFERRY_JDK 换一个
    System.getenv("FREEFERRY_JDK")?.let { javaHome = it }
    jvmArgs(*options, "--add-opens=java.desktop/sun.lwawt=ALL-UNNAMED")
    nativeDistributions {
        targetFormats(TargetFormat.Dmg)
        packageName = "FreeFerry"
        packageVersion = release
        modules("java.instrument", "jdk.unsupported")
        macOS {
            bundleID = "app.freeferry"
            iconFile = file("icon.icns")
            minimumSystemVersion = "12.0"
            infoPlist { extraKeysRawXml = file("info.plist.xml").readText() }
        }
    }
}

/** 内核和增强模式的系统组件由 kernel/build.sh mac 编好，放进应用的程序目录，再由内到外签名。没有开发者账号，用的是临时签名。 */
val core = rootProject.file("kernel/out/freeferry-core")
val programs = listOf(core, core.resolveSibling("freeferry-helper"))
tasks.matching { it.name == "createDistributable" }.configureEach {
    inputs.files(programs)
    doLast {
        val app = layout.buildDirectory.dir("compose/binaries/main/app/FreeFerry.app").get().asFile
        val inside = programs.map { program -> app.resolve("Contents/MacOS/${program.name}").also { program.copyTo(it, overwrite = true).setExecutable(true, false) } }
        val libraries = app.walk().filter { it.extension == "dylib" && !it.path.contains("/runtime/") }
        for (part in libraries + inside + app.resolve("Contents/runtime") + app) {
            check(ProcessBuilder("codesign", "--force", "--sign", "-", "--timestamp=none", part.path).inheritIO().start().waitFor() == 0) { "签名失败：$part" }
        }
    }
}
tasks.withType<JavaExec>().configureEach { systemProperty("freeferry.core", core.path) }

/**
 * Windows 版的程序目录，在哪种电脑上都能拼：jpackage 只肯在 Windows 上跑，但它要做的就是下面这几步。
 * 运行环境用 JetBrains Runtime，界面才能铺进标题栏。
 */
tasks.register("windowsApp") {
    val jars = configurations.runtimeClasspath.get() + tasks.jar.get().outputs.files
    val kernel = rootProject.file("kernel/out/freeferry-core.exe")
    val art = file("windows")
    val app = layout.buildDirectory.dir("windows/FreeFerry").get().asFile
    val temp = temporaryDir
    val version = release
    val flags = options
    dependsOn(tasks.jar)
    inputs.files(jars, kernel, art)
    outputs.dir(app)
    doLast {
        fun run(vararg command: String) = check(ProcessBuilder(*command).directory(temp).inheritIO().start().waitFor() == 0) { "没成：${command.take(4)}" }
        val jdk = File(checkNotNull(System.getenv("FREEFERRY_JDK_WINDOWS")) { "先设 FREEFERRY_JDK_WINDOWS" })
        val host = File(System.getenv("FREEFERRY_JDK") ?: System.getProperty("java.home"), "bin").path
        app.deleteRecursively()
        run(
            "$host/jlink", "--module-path", "$jdk/jmods", "--add-modules", "java.desktop,java.instrument,jdk.unsupported,jdk.crypto.ec",
            "--strip-debug", "--no-header-files", "--no-man-pages", "--output", "$app/runtime",
        )
        // 命令行用的几个程序不带
        app.resolve("runtime/bin").listFiles()!!.filter { it.extension == "exe" }.forEach(File::delete)
        // 界面用自己带的字体
        app.resolve("runtime/lib/fonts").deleteRecursively()
        val inside = app.resolve("app").apply { mkdirs() }
        val names = mutableListOf<String>()
        for (jar in jars.files) ZipFile(jar).use { zip ->
            if (zip.getEntry("skiko-windows-x64.dll") != null) for (name in listOf("skiko-windows-x64.dll", "icudtl.dat")) {
                zip.getInputStream(zip.getEntry(name)).use { from -> inside.resolve(name).outputStream().use(from::copyTo) }
            } else {
                // 有两家的库同名
                val name = generateSequence(1) { it + 1 }.map { if (it == 1) jar.name else "${jar.nameWithoutExtension}-$it.jar" }.first { it !in names }
                names += name
                jar.copyTo(inside.resolve(name))
            }
        }
        // 启动程序就是 jpackage 自带的那个，它照着 app/FreeFerry.cfg 起 Java。
        // 原样用，不改图标和版本信息：改过的谁也没见过，杀毒软件会当成木马。图标由快捷方式去指
        run("$host/jmod", "extract", "--dir", "$temp/jpackage", "$jdk/jmods/jdk.jpackage.jmod")
        temp.resolve("jpackage/classes/jdk/jpackage/internal/resources/jpackageapplauncherw.exe").copyTo(app.resolve("FreeFerry.exe"))
        temp.resolve("jpackage").deleteRecursively()
        art.resolve("icon.ico").copyTo(inside.resolve("FreeFerry.ico"))
        inside.resolve("FreeFerry.cfg").writeText(buildString {
            append("[Application]\n")
            names.forEach { append("app.classpath=\$APPDIR\\$it\n") }
            append("app.mainclass=app.freeferry.desktop.MainKt\n\n[JavaOptions]\njava-options=-Djpackage.app-version=$version\n")
            (flags.toList() + listOf("-Dcompose.application.configure.swing.globals=true", "-Dskiko.library.path=\$APPDIR")).forEach { append("java-options=$it\n") }
        })
        val core = kernel.copyTo(app.resolve("freeferry-core.exe"))
        // 它只认 winres.json 旁边的文件
        for (name in listOf("icon.ico", "manifest.xml")) art.resolve(name).copyTo(temp.resolve(name), overwrite = true)
        val info = mapOf("ProductName" to "FreeFerry", "FileDescription" to "FreeFerry 内核", "FileVersion" to version, "ProductVersion" to version, "OriginalFilename" to core.name, "LegalCopyright" to "GPL-3.0")
        temp.resolve("winres.json").writeText(groovy.json.JsonOutput.toJson(mapOf(
            "RT_GROUP_ICON" to mapOf("APP" to mapOf("0000" to "icon.ico")),
            "RT_MANIFEST" to mapOf("#1" to mapOf("0409" to "manifest.xml")),
            "RT_VERSION" to mapOf("#1" to mapOf("0409" to mapOf("fixed" to mapOf("file_version" to version, "product_version" to version), "info" to mapOf("0804" to info)))),
        )))
        run("go", "run", "github.com/tc-hib/go-winres@v0.3.3", "patch", "--no-backup", "--delete", "--authenticode", "remove", "--in", "$temp/winres.json", core.path)
    }
}
