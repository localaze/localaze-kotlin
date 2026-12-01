// The generator: a build-time command, never linked into an app.
//
// It shares two source files with the runtime, the JSON reader and the base
// URL rule, compiled in rather than depended on: the runtime keeps both
// internal, and the generator emits text, so it needs nothing else from the
// runtime at all.

plugins {
    kotlin("jvm")
    `maven-publish`
    signing
}

group = "com.localaze"
version = rootProject.version

repositories {
    mavenCentral()
}

// The runtime's source directory is added, then narrowed to those two files. The
// include patterns apply across both directories, so the generator's own
// package is listed too.
sourceSets["main"].kotlin {
    srcDir("${rootDir}/src/main/kotlin")
    // The bounded GET the Android transport uses, so redirects, the body cap
    // and the deadline behave the same in both and are tested here, on the JVM.
    srcDir("${rootDir}/android/src/main/kotlin")
    include(
        "dev/sharpy/localaze/Json.kt",
        "dev/sharpy/localaze/BaseUrl.kt",
        "dev/sharpy/localaze/http/**",
        "dev/sharpy/localaze/generator/**",
    )
}

dependencies {
    testImplementation(kotlin("test"))
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_1_8)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

// Maven Central requires sources and javadoc beside every jar, including one
// that is run rather than linked. The generator's documentation is the README.
val sourcesJar by tasks.registering(Jar::class) {
    archiveBaseName.set("localaze-generator")
    archiveClassifier.set("sources")
    from(sourceSets["main"].allSource)
}
val javadocJar by tasks.registering(Jar::class) {
    archiveBaseName.set("localaze-generator")
    archiveClassifier.set("javadoc")
    from(rootProject.file("README.md"))
}

// One self-contained jar, so a build machine runs `java -jar` with nothing
// else installed: the Kotlin standard library goes inside.
tasks.jar {
    archiveBaseName.set("localaze-generator")
    archiveVersion.set("")
    manifest { attributes("Main-Class" to "dev.sharpy.localaze.generator.MainKt") }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(configurations.runtimeClasspath.map { classpath -> classpath.map { if (it.isDirectory) it else zipTree(it) } })
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/**")
}

tasks.test {
    useJUnitPlatform()
    dependsOn(tasks.jar)
    systemProperty("localaze.fixtures", "${rootDir}/contract/fixtures")
    systemProperty("localaze.golden", "${rootDir}/src/test/kotlin/dev/sharpy/localaze/golden/Localaze.g.kt")
    systemProperty("localaze.generatorJar", tasks.jar.get().archiveFile.get().asFile.path)
    testLogging { events("passed", "failed") }
}

// The self-contained jar is the artifact. An app's build resolves it like any
// other dependency and runs it with `java -jar`; it is never on a classpath.
publishing {
    publications {
        create<MavenPublication>("generator") {
            artifactId = "localaze-generator"
            artifact(tasks.jar)
            artifact(sourcesJar)
            artifact(javadocJar)
            localazePom("Localaze generator", "Generates typed Kotlin accessors and catalogs from a published Localaze release.")
        }
    }
    repositories {
        maven {
            name = "staging"
            url = uri(localazeStagingDir(rootDir))
        }
    }
}

localazeSigning(publishing.publications)
