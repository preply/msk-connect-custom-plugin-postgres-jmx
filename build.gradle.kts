import com.github.jengelman.gradle.plugins.shadow.transformers.ApacheNoticeResourceTransformer
import com.github.jengelman.gradle.plugins.shadow.transformers.MergeLicenseResourceTransformer
import org.gradle.process.ExecOperations
import java.util.zip.ZipFile
import javax.inject.Inject

plugins {
    java
    alias(libs.plugins.shadow)
    alias(libs.plugins.spotless)
    alias(libs.plugins.spotbugs)
    checkstyle
}

extra.set("connectorClass", "com.preply.kafka.connect.debezium.postgres.metrics.DebeziumPostgresMetricsConnector")
val connectorClass = extra.get("connectorClass") as String

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(17)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(libs.debezium.connector.postgres) {
        // connect-api/kafka-clients and their transitive deps (zstd-jni, lz4, snappy,
        // jakarta.ws.rs) come from the Kafka Connect runtime; the official Debezium
        // plugin archive does not ship them either.
        exclude(group = "org.apache.kafka")
    }
    implementation(platform(libs.aws.bom))
    implementation(libs.aws.cloudwatch) {
        // CloudWatchClient is the sync client (apache-client); the async Netty client is unused.
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }

    // Provided by the Kafka Connect runtime
    compileOnly(libs.kafka.connect.api)
    compileOnly(libs.slf4j.api)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    // compileOnly deps are not on the test classpath by default
    testImplementation(libs.kafka.connect.api)
    testImplementation(libs.slf4j.api)
}

spotless {
    java {
        googleJavaFormat(
            libs.versions.google.java.format
                .get(),
        )
        removeUnusedImports()
        importOrder()
    }
    kotlinGradle {
        ktlint(libs.versions.ktlint.get())
    }
}

checkstyle {
    toolVersion = libs.versions.checkstyle.get()
    configFile = layout.projectDirectory.file("config/checkstyle/checkstyle.xml").asFile
    maxWarnings = 0
    isIgnoreFailures = false
}

// Checkstyle 13+ needs Java 21+ to run, while the code itself is compiled for Java 17;
// run it on the same JDK 25 as the Gradle daemon.
tasks.withType<Checkstyle>().configureEach {
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(25) }
}

spotbugs {
    toolVersion =
        libs.versions.spotbugs.tool
            .get()
    effort = com.github.spotbugs.snom.Effort.MAX
    reportLevel = com.github.spotbugs.snom.Confidence.MEDIUM
    excludeFilter = layout.projectDirectory.file("config/spotbugs/exclude.xml")
    ignoreFailures = false
}

tasks.spotbugsMain {
    reports.create("html") { required = true }
}

tasks.spotbugsTest {
    enabled = false
}

tasks.test {
    useJUnitPlatform()
}

tasks.compileJava {
    options.encoding = "UTF-8"
}

tasks.jar {
    archiveClassifier = "plain"
}

tasks.shadowJar {
    archiveClassifier = ""
    // Let duplicate service, NOTICE and LICENSE files reach the merge transformers instead of
    // being dropped; all other duplicates keep the default EXCLUDE.
    filesMatching(listOf("META-INF/services/**", "META-INF/NOTICE*", "META-INF/LICENSE*")) {
        duplicatesStrategy = DuplicatesStrategy.INCLUDE
    }
    mergeServiceFiles()
    // Keep the NOTICE and LICENSE content of every bundled library (AWS SDK, HttpClient, ...).
    transform(ApacheNoticeResourceTransformer::class.java) {
        addHeader = false
    }
    transform(MergeLicenseResourceTransformer::class.java) {
        artifactLicense = layout.projectDirectory.file("LICENSE")
        artifactLicenseSpdxId = "MIT"
    }
    // The Kafka Connect runtime provides Kafka, logging and Jackson; keep them out of the plugin.
    dependencies {
        exclude(dependency("org.apache.kafka:.*:.*"))
        exclude(dependency("org.slf4j:.*:.*"))
        exclude(dependency("ch.qos.logback:.*:.*"))
        exclude(dependency("org.apache.logging.log4j:.*:.*"))
        exclude(dependency("log4j:.*:.*"))
        exclude(dependency("com.fasterxml.jackson.*:.*:.*"))
        // Annotation-only dependency of the PostgreSQL driver; the official Debezium archive omits it.
        exclude(dependency("org.checkerframework:.*:.*"))
    }
}

tasks.assemble {
    dependsOn(tasks.shadowJar)
}

val verifyPluginJar =
    tasks.register("verifyPluginJar") {
        group = "verification"
        description = "Checks the plugin JAR contents (no runtime-provided libs, required classes present)."
        val jarFile = tasks.shadowJar.flatMap { it.archiveFile }
        val connectorFqcn = connectorClass
        dependsOn(tasks.shadowJar)
        inputs.file(jarFile)

        doLast {
            val forbiddenPrefixes =
                listOf(
                    // Provided by the Kafka Connect runtime
                    "org/apache/kafka/",
                    "org/slf4j/",
                    "ch/qos/",
                    "org/apache/logging/",
                    "org/apache/log4j/",
                    "com/fasterxml/jackson/",
                    // Transitive deps of kafka-clients/connect-api (zstd-jni and its native
                    // libs, lz4, snappy, jakarta.ws.rs); also provided by the runtime
                    "com/github/luben/",
                    "net/jpountz/",
                    "org/xerial/snappy/",
                    "jakarta/ws/rs/",
                    "linux/",
                    "win/",
                    "darwin/",
                    "freebsd/",
                    "aix/",
                )
            val required =
                listOf(
                    connectorFqcn.replace('.', '/') + ".class",
                    "io/debezium/connector/postgresql/PostgresConnector.class",
                    "org/postgresql/Driver.class",
                    "software/amazon/awssdk/services/cloudwatch/CloudWatchClient.class",
                )
            val serviceEntry = "META-INF/services/org.apache.kafka.connect.source.SourceConnector"
            val problems = mutableListOf<String>()

            ZipFile(jarFile.get().asFile).use { zip ->
                val names =
                    zip
                        .entries()
                        .asSequence()
                        .map { it.name }
                        .toList()
                val forbidden = names.filter { n -> forbiddenPrefixes.any { n.startsWith(it) } }
                if (forbidden.isNotEmpty()) {
                    problems += "Forbidden entries (provided by Kafka Connect runtime):\n" +
                        forbidden.take(20).joinToString("\n") { "  $it" } +
                        (if (forbidden.size > 20) "\n  ... and ${forbidden.size - 20} more" else "")
                }
                required.filter { it !in names }.forEach { problems += "Missing required entry: $it" }
                val service = zip.getEntry(serviceEntry)
                if (service == null) {
                    problems += "Missing $serviceEntry"
                } else {
                    val lines =
                        zip
                            .getInputStream(service)
                            .bufferedReader()
                            .readLines()
                            .map { it.trim() }
                    if (connectorFqcn !in lines) {
                        problems += "$serviceEntry does not list $connectorFqcn"
                    }
                }
            }
            if (problems.isNotEmpty()) {
                throw GradleException("Plugin JAR verification failed:\n" + problems.joinToString("\n"))
            }
        }
    }

tasks.check {
    dependsOn(verifyPluginJar)
}

// ---------------------------------------------------------------------------
// End-to-end tests (Docker Compose): ./gradlew e2eTestKafka3 | e2eTestKafka4 | e2eTest
// Not part of `check`; they need a local Docker daemon. See e2e/README.md.
// ---------------------------------------------------------------------------

val prepareE2ePlugin =
    tasks.register<Sync>("prepareE2ePlugin") {
        group = "verification"
        description = "Copies the plugin JAR into build/e2e-plugin for the e2e Kafka Connect worker."
        from(tasks.shadowJar)
        into(layout.buildDirectory.dir("e2e-plugin/msk-connect-debezium-postgres-jmx"))
    }

/** Dumps the Connect worker logs and tears the compose project down (always, ignoring failures). */
abstract class E2eDownTask : DefaultTask() {
    @get:Inject
    abstract val execOps: ExecOperations

    @get:Input
    abstract val composeProject: Property<String>

    @get:Internal
    abstract val composeDir: DirectoryProperty

    @get:Input
    abstract val env: MapProperty<String, String>

    @TaskAction
    fun down() {
        listOf(
            listOf("logs", "--no-color", "--tail=300", "connect"),
            listOf("down", "-v"),
        ).forEach { args ->
            execOps.exec {
                workingDir = composeDir.get().asFile
                environment(env.get())
                commandLine(listOf("docker", "compose", "-p", composeProject.get()) + args)
                isIgnoreExitValue = true
            }
        }
    }
}

val e2eKafkaTasks =
    listOf(3, 4).map { major ->
        val composeProject = "e2e-kafka$major"
        val composeEnv =
            mapOf(
                "KAFKA_VERSION" to providers.gradleProperty("e2e.kafka$major.version").get(),
                "CONNECTOR_CLASS" to connectorClass,
            )
        val down =
            tasks.register<E2eDownTask>("e2eDownKafka$major") {
                group = "verification"
                description = "Prints Connect logs and removes the $composeProject compose project."
                this.composeProject.set(composeProject)
                composeDir.set(layout.projectDirectory.dir("e2e"))
                env.set(composeEnv)
            }
        tasks.register<Exec>("e2eTestKafka$major") {
            group = "verification"
            description = "Runs the Docker Compose e2e test against Kafka ${composeEnv["KAFKA_VERSION"]}."
            dependsOn(prepareE2ePlugin)
            workingDir = layout.projectDirectory.dir("e2e").asFile
            environment(composeEnv)
            commandLine(
                "docker",
                "compose",
                "-p",
                composeProject,
                "up",
                "--build",
                "--abort-on-container-exit",
                "--exit-code-from",
                "tester",
            )
            finalizedBy(down)
        }
    }

tasks.register("e2eTest") {
    group = "verification"
    description = "Runs the e2e tests against all supported Kafka versions."
    dependsOn(e2eKafkaTasks)
}
