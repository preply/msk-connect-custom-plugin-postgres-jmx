import com.github.jengelman.gradle.plugins.shadow.transformers.ApacheNoticeResourceTransformer
import com.github.jengelman.gradle.plugins.shadow.transformers.MergeLicenseResourceTransformer
import org.gradle.process.ExecOperations
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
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
        // CloudWatchClient is the sync client (apache5-client); the async Netty client is unused.
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    }
    // The MSK Connect worker classpath has its own AWS SDK, whose apache-client registers
    // software.amazon.awssdk.http.apache.ApacheSdkHttpService. Kafka Connect loads software.amazon.awssdk classes
    // from the plugin first, so the plugin needs its own copy of that class: otherwise the SDK's ServiceLoader
    // fails with "ApacheSdkHttpService not a subtype". The SDK still picks apache5-client, which it ranks first.
    implementation(libs.aws.apache.client)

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

/** Attributes of a resolvable configuration that resolves to runtime jars, like runtimeClasspath. */
fun AttributeContainer.javaRuntimeJars() {
    attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
    attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
    attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
    attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
    attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.STANDARD_JVM))
}

// The AWS Secrets Manager config provider for the custom plugin ZIP (./gradlew pluginZip); the plugin JAR
// doesn't bundle it. It resolves together with the plugin's own dependencies, so the AWS SDK BOM gives its
// SDK modules the same versions as the copies inside the JAR.
val secretsProvider =
    configurations.dependencyScope("secretsProvider") {
        description = "The AWS Secrets Manager config provider added to the plugin ZIP."
    }
val secretsProviderClasspath =
    configurations.resolvable("secretsProviderClasspath") {
        extendsFrom(configurations.implementation.get(), configurations.runtimeOnly.get(), secretsProvider.get())
        attributes { javaRuntimeJars() }
    }

dependencies {
    secretsProvider(libs.csid.secrets.provider.aws) {
        // The plugin JAR has the SDK's sync HTTP clients (apache5-client and apache-client); keep the
        // provider's other HTTP clients out of the ZIP.
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
        exclude(group = "software.amazon.awssdk", module = "url-connection-client")
        exclude(group = "software.amazon.awssdk", module = "aws-crt-client")
        // Provided by the Kafka Connect runtime, as for the plugin JAR.
        exclude(group = "org.apache.kafka")
        exclude(group = "org.slf4j")
        exclude(group = "com.fasterxml.jackson.core")
    }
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

// Entries the Kafka Connect runtime provides; neither the plugin JAR nor the ZIP may contain them.
val runtimeProvidedPrefixes =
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

val verifyPluginJar =
    tasks.register("verifyPluginJar") {
        group = "verification"
        description = "Checks the plugin JAR contents (no runtime-provided libs, required classes present)."
        val jarFile = tasks.shadowJar.flatMap { it.archiveFile }
        val connectorFqcn = connectorClass
        val forbiddenPrefixes = runtimeProvidedPrefixes
        dependsOn(tasks.shadowJar)
        inputs.file(jarFile)

        doLast {
            val required =
                listOf(
                    connectorFqcn.replace('.', '/') + ".class",
                    "io/debezium/connector/postgresql/PostgresConnector.class",
                    "org/postgresql/Driver.class",
                    "software/amazon/awssdk/services/cloudwatch/CloudWatchClient.class",
                    "software/amazon/awssdk/http/apache/ApacheSdkHttpService.class",
                )
            // Service files and the providers each must list.
            val requiredServices =
                mapOf(
                    "META-INF/services/org.apache.kafka.connect.source.SourceConnector" to listOf(connectorFqcn),
                    "META-INF/services/software.amazon.awssdk.http.SdkHttpService" to
                        listOf(
                            "software.amazon.awssdk.http.apache5.Apache5SdkHttpService",
                            "software.amazon.awssdk.http.apache.ApacheSdkHttpService",
                        ),
                )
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
                requiredServices.forEach { (serviceEntry, providers) ->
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
                        providers.filter { it !in lines }.forEach { problems += "$serviceEntry does not list $it" }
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
// Custom plugin ZIP: ./gradlew pluginZip -> build/distributions/<name>-<version>.zip
// The plugin JAR plus the AWS Secrets Manager config provider jars it doesn't already contain.
// ---------------------------------------------------------------------------

/** group:module of a resolved artifact, or null for a non-module (project or file) artifact. */
fun moduleKey(artifact: ResolvedArtifactResult): String? =
    (artifact.id.componentIdentifier as? ModuleComponentIdentifier)?.let { "${it.group}:${it.module}" }

val pluginZip =
    tasks.register<Zip>("pluginZip") {
        group = "build"
        description = "Builds the custom plugin ZIP: the plugin JAR and the AWS Secrets Manager config provider."
        val providerJars =
            secretsProviderClasspath.get().incoming.artifacts.resolvedArtifacts.zip(
                configurations.runtimeClasspath
                    .get()
                    .incoming.artifacts.resolvedArtifacts,
            ) { all, plugin ->
                // Libraries on the plugin's runtime classpath are in the JAR, or provided by the runtime.
                val inPlugin = plugin.mapNotNull(::moduleKey).toSet()
                all.filter { moduleKey(it) !in inPlugin }.map { it.file }
            }
        into("lib") {
            from(tasks.shadowJar)
            from(providerJars)
        }
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }

val verifyPluginZip =
    tasks.register("verifyPluginZip") {
        group = "verification"
        description = "Checks the plugin ZIP: aligned versions, no HTTP client outside the JAR, no runtime-provided libs."
        val zipFile = pluginZip.flatMap { it.archiveFile }
        val jarName = tasks.shadowJar.flatMap { it.archiveFileName }
        val forbiddenPrefixes = runtimeProvidedPrefixes
        val versions = { c: Configuration ->
            c.incoming.artifacts.resolvedArtifacts.map { arts ->
                arts
                    .mapNotNull { it.id.componentIdentifier as? ModuleComponentIdentifier }
                    .associate { "${it.group}:${it.module}" to it.version }
            }
        }
        val zipVersions = versions(secretsProviderClasspath.get())
        val pluginVersions = versions(configurations.runtimeClasspath.get())
        dependsOn(pluginZip)
        inputs.file(zipFile)

        doLast {
            val problems = mutableListOf<String>()
            // A library shared with the plugin isn't added to the ZIP, so the provider gets the JAR's copy.
            val plugin = pluginVersions.get()
            zipVersions.get().forEach { (module, version) ->
                val inJar = plugin[module]
                if (inJar != null && inJar != version) {
                    problems += "$module: the provider resolves $version, but the plugin uses $inJar"
                }
            }
            val httpServices =
                listOf(
                    "META-INF/services/software.amazon.awssdk.http.SdkHttpService",
                    "META-INF/services/software.amazon.awssdk.http.async.SdkAsyncHttpService",
                )
            val providerClass = "io/confluent/csid/config/provider/aws/SecretsManagerConfigProvider.class"
            var providerFound = false
            ZipFile(zipFile.get().asFile).use { zip ->
                val jars =
                    zip
                        .entries()
                        .asSequence()
                        .filter { it.name.endsWith(".jar") }
                        .toList()
                if (jars.none { it.name == "lib/${jarName.get()}" }) problems += "Missing lib/${jarName.get()}"
                jars.filter { it.name != "lib/${jarName.get()}" }.forEach { jar ->
                    ZipInputStream(zip.getInputStream(jar)).use { inner ->
                        generateSequence { inner.nextEntry }.map { it.name }.forEach { n ->
                            if (forbiddenPrefixes.any { n.startsWith(it) }) {
                                problems += "${jar.name} contains $n (provided by the Kafka Connect runtime)"
                            }
                            if (n in httpServices) problems += "${jar.name} registers another AWS SDK HTTP client ($n)"
                            if (n == providerClass) providerFound = true
                        }
                    }
                }
            }
            if (!providerFound) problems += "Missing $providerClass"
            if (problems.isNotEmpty()) {
                throw GradleException("Plugin ZIP verification failed:\n" + problems.distinct().joinToString("\n"))
            }
        }
    }

tasks.assemble {
    dependsOn(pluginZip)
}

tasks.check {
    dependsOn(verifyPluginZip)
}

// ---------------------------------------------------------------------------
// End-to-end tests (Docker Compose): ./gradlew e2eTestKafka3 | e2eTestKafka4 | e2eTest
// Not part of `check`; they need a local Docker daemon. See e2e/README.md.
// ---------------------------------------------------------------------------

val prepareE2ePlugin =
    tasks.register<Sync>("prepareE2ePlugin") {
        group = "verification"
        description = "Unpacks the plugin ZIP into build/e2e-plugin for the e2e Kafka Connect worker."
        from(zipTree(pluginZip.flatMap { it.archiveFile }))
        into(layout.buildDirectory.dir("e2e-plugin/msk-connect-debezium-postgres-jmx"))
    }

// The MSK Connect worker has its own AWS SDK on its classpath, with the Apache HttpClient 4 SDK HTTP client
// (apache-client), which registers software.amazon.awssdk.http.apache.ApacheSdkHttpService. The e2e worker gets
// the same on its classpath (CLASSPATH in e2e/docker-compose.yml), so the e2e test catches a plugin that can't
// load the worker's HTTP client registration.
val e2eWorkerLibs =
    configurations.dependencyScope("e2eWorkerLibs") {
        description = "Libraries added to the e2e Kafka Connect worker classpath, as on MSK Connect."
    }
val e2eWorkerLibsClasspath =
    configurations.resolvable("e2eWorkerLibsClasspath") {
        extendsFrom(e2eWorkerLibs.get())
        attributes { javaRuntimeJars() }
    }

dependencies {
    e2eWorkerLibs(platform(libs.aws.bom))
    e2eWorkerLibs(libs.aws.apache.client) {
        // The Kafka image has its own logging libraries.
        exclude(group = "org.slf4j")
    }
}

val prepareE2eWorkerLibs =
    tasks.register<Sync>("prepareE2eWorkerLibs") {
        group = "verification"
        description = "Copies the e2e worker classpath libraries into build/e2e-worker-libs."
        from(e2eWorkerLibsClasspath)
        into(layout.buildDirectory.dir("e2e-worker-libs"))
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
            dependsOn(prepareE2ePlugin, prepareE2eWorkerLibs)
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
