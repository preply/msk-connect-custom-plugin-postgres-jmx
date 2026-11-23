import java.util.zip.ZipFile

plugins {
    java
    alias(libs.plugins.shadow)
}

extra.set("connectorClass", "com.preply.msk.debezium.postgres.connect.DebeziumPostgresMetricsConnector")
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
    implementation(libs.debezium.connector.postgres)
    implementation(libs.debezium.core)
    implementation(libs.glue.converter)
    implementation(platform(libs.aws.bom))
    implementation(libs.aws.cloudwatch)
    implementation(libs.aws.secretsmanager)
    implementation(libs.aws.sts)

    // Provided by the Kafka Connect runtime
    compileOnly(libs.kafka.connect.api)
    compileOnly(libs.slf4j.api)
    compileOnly(libs.jackson.core)
    compileOnly(libs.jackson.databind)
    compileOnly(libs.jackson.annotations)
    compileOnly(libs.jackson.datatype.jsr310)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    // compileOnly deps are not on the test classpath by default
    testImplementation(libs.kafka.connect.api)
    testImplementation(libs.slf4j.api)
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
    // Let duplicate service files reach the merge transformer instead of being dropped;
    // all other duplicates (the Glue converter jar overlaps other deps) keep the default EXCLUDE.
    filesMatching("META-INF/services/**") {
        duplicatesStrategy = DuplicatesStrategy.INCLUDE
    }
    mergeServiceFiles()
    // The Glue converter artifact is itself an uber-jar that embeds Kafka and slf4j classes;
    // the Kafka Connect runtime provides these, so strip them by path as well.
    exclude(
        "org/apache/kafka/**",
        "org/slf4j/**",
        "ch/qos/**",
        "org/apache/logging/**",
        "org/apache/log4j/**"
    )
    dependencies {
        exclude(dependency("org.apache.kafka:.*:.*"))
        exclude(dependency("org.slf4j:.*:.*"))
        exclude(dependency("ch.qos.logback:.*:.*"))
        exclude(dependency("org.apache.logging.log4j:.*:.*"))
        exclude(dependency("log4j:.*:.*"))
        exclude(dependency("com.fasterxml.jackson.*:.*:.*"))
    }
}

tasks.assemble {
    dependsOn(tasks.shadowJar)
}

val verifyPluginJar = tasks.register("verifyPluginJar") {
    group = "verification"
    description = "Checks the plugin JAR contents (no runtime-provided libs, required classes present)."
    val jarFile = tasks.shadowJar.flatMap { it.archiveFile }
    val connectorFqcn = connectorClass
    dependsOn(tasks.shadowJar)
    inputs.file(jarFile)

    doLast {
        val forbiddenPrefixes = listOf(
            "org/apache/kafka/", "org/slf4j/", "ch/qos/", "org/apache/logging/", "org/apache/log4j/"
        )
        val required = listOf(
            connectorFqcn.replace('.', '/') + ".class",
            "io/debezium/connector/postgresql/PostgresConnector.class",
            "org/postgresql/Driver.class",
            "software/amazon/awssdk/services/cloudwatch/CloudWatchClient.class"
        )
        val serviceEntry = "META-INF/services/org.apache.kafka.connect.source.SourceConnector"
        val problems = mutableListOf<String>()

        ZipFile(jarFile.get().asFile).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()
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
                val lines = zip.getInputStream(service).bufferedReader().readLines().map { it.trim() }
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
