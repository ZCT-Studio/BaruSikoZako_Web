import org.gradle.api.tasks.bundling.Jar

plugins {
    java
}

group = "io.github.zct_studio"
version = "1.0.0"

repositories {
    mavenCentral()
}

java {
    toolchain { languageVersion = JavaLanguageVersion.of(17) }
    withSourcesJar()
}

/*
 * The BaruSikoZako public API jar is a compile-time and test-time input only.
 * Override with -PbarusikozakoApiJar=<path> when the main mod lives elsewhere.
 */
fun versionScore(name: String): Int {
    val match = Regex("""(\d+)\.(\d+)\.(\d+)""").find(name) ?: return 0
    val (a, b, c) = match.destructured
    return a.toInt() * 1_000_000 + b.toInt() * 1_000 + c.toInt()
}

val apiJar: File = run {
    val explicit = providers.gradleProperty("barusikozakoApiJar").orNull?.let { file(it) }
    if (explicit != null) {
        explicit
    } else {
        val libs = file("../BaruSikoZako/api/common/build/libs")
        val candidates = libs.listFiles { f: File ->
            f.name.startsWith("public-api-") && f.name.endsWith(".jar")
        }?.toList() ?: listOf<File>()
        candidates.maxByOrNull { f: File -> versionScore(f.name) }
            ?: file("../BaruSikoZako/api/common/build/libs/public-api-1.3.0.jar")
    }
}

if (!apiJar.isFile) {
    throw GradleException(
        "BaruSikoZako public API jar not found: ${apiJar.path}\n" +
            "Build it with ':api:common:jar' in the BaruSikoZako repository, or pass -PbarusikozakoApiJar=<path>."
    )
}

dependencies {
    compileOnly(files(apiJar))
    testImplementation(files(apiJar))
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.13.4")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Xlint:-serial", "-Xlint:-processing"))
    options.release = 17
}

val productManifest = mapOf(
    "Implementation-Title" to "BaruSikoZako Web",
    "Implementation-Version" to project.version.toString(),
    "Implementation-Vendor" to "ZCT Studio",
    "Specification-Version" to "1",
    "Multi-Release" to "false"
)

/*
 * Forge loads every mod JAR as a resource pack and requires pack.mcmeta at the
 * archive root. The file is a single cross-version template: old Minecraft
 * (<= 1.21.1) reads pack_format/supported_formats, new Minecraft (26.x) reads
 * min_format/max_format and ignores the legacy pair. Because the declared range
 * starts below format 82, both legacy fields must stay present. One archive
 * therefore works on every supported target and no per-version build is needed.
 */
fun Jar.productJar() {
    manifest { attributes(productManifest) }
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    duplicatesStrategy = DuplicatesStrategy.FAIL
}

tasks.jar {
    archiveBaseName = "barusikozako_web"
    productJar()
}

tasks.processResources {
    val version = project.version.toString()
    inputs.property("version", version)
    listOf(
        "fabric.mod.json",
        "META-INF/mods.toml",
        "META-INF/neoforge.mods.toml",
        "barusikozako_web-version.properties"
    ).forEach { path ->
        filesMatching(path) {
            expand(mapOf("version" to version))
        }
    }
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "512m"
    systemProperty("java.awt.headless", "true")
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = false
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
    // Tests bind loopback ports and generate throwaway keystores.
    systemProperty("barusikozako_web.test.keystore", layout.buildDirectory.file("test-tls/server.p12").get().asFile.absolutePath)
}

val bench = tasks.register<JavaExec>("bench") {
    group = "verification"
    description = "Runs the resource and latency benchmark against an in-process fake backend."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "io.github.zct_studio.barusikozako_web.bench.Benchmark"
    maxHeapSize = "256m"
    systemProperty("barusikozako_web.test.keystore", layout.buildDirectory.file("test-tls/server.p12").get().asFile.absolutePath)
    args(layout.buildDirectory.dir("bench").get().asFile.absolutePath)
}
