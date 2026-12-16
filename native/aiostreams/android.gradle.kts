import groovy.json.JsonSlurper
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

// Applied by app/build.gradle.kts: AIOStreams on the device, for the Full flavor only.
// manifest.json is the one a release of the "Embedded Android runtime" workflow in
// chrisk325/AIOStreams publishes. Each file it names is downloaded once into prebuilt/
// and must match its SHA-256. Node, the engine and impersonate are PIE executables named
// lib*.so so the package manager installs them where the app may run them; the server is an asset.
// Skip it with -PaiostreamsEmbedded=false. With no release pinned (tag null), Full builds
// leave it out, and the app hides the integration.
// The task's action only uses values copied into it, so the configuration cache can
// store it: nothing in it refers back to this script.
val prepare = tasks.register("prepareLocalAioStreams") {
    group = "build"
    description = "Puts the pinned AIOStreams runtime where the Full flavor packages it."
    val nativeRoot = rootProject.file("native/aiostreams")
    val manifestFile = File(nativeRoot, "manifest.json")
    val enabled = providers.gradleProperty("aiostreamsEmbedded").map { it != "false" }.orElse(true).get()
    val offline = gradle.startParameter.isOffline
    val generated = layout.buildDirectory.dir("generated/aiostreams")
    inputs.file(manifestFile)
    inputs.property("enabled", enabled)
    outputs.dir(generated)
    doLast {
        val programs = listOf("libaiostreams_node.so", "libaiostreams_engine.so", "libaiostreams_impersonate.so")

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        // The cached copy of entry, downloaded and checked when missing or different.
        fun fetch(entry: Map<*, *>, cached: File): File {
            val expected = entry["sha256"] as String
            check(expected.matches(Regex("[0-9a-f]{64}"))) { "Invalid AIOStreams checksum for ${entry["name"]}" }
            if (cached.exists() && sha256(cached) == expected) return cached
            check(!offline) {
                "AIOStreams ${entry["name"]} is missing or corrupt. Run once online, or pass -PaiostreamsEmbedded=false."
            }
            val url = entry["url"] as String
            check(url.matches(Regex("https://github\\.com/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/releases/download/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))) {
                "Invalid AIOStreams download URL $url"
            }
            cached.parentFile.mkdirs()
            val temporary = File.createTempFile("aiostreams-", ".part", cached.parentFile)
            try {
                logger.lifecycle("Downloading verified AIOStreams ${entry["name"]}")
                val connection = java.net.URI(url).toURL().openConnection()
                connection.connectTimeout = 30000
                connection.readTimeout = 300000
                connection.getInputStream().use { input -> temporary.outputStream().use { input.copyTo(it) } }
                check(sha256(temporary) == expected) { "AIOStreams ${entry["name"]} failed SHA-256 verification" }
                Files.move(temporary.toPath(), cached.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally {
                temporary.delete()
            }
            return cached
        }

        val out = generated.get().asFile
        out.deleteRecursively()
        File(out, "jniLibs").mkdirs()
        File(out, "assets").mkdirs()
        val manifest = JsonSlurper().parse(manifestFile) as Map<*, *>
        val tag = manifest["tag"] as String?
        if (!enabled || tag == null) {
            logger.lifecycle("AIOStreams on device: no runtime pinned in native/aiostreams/manifest.json; left out")
            return@doLast
        }
        val cache = File(nativeRoot, "prebuilt/$tag")
        val server = manifest["server"] as Map<*, *>
        fetch(server, File(cache, server["name"] as String))
            .copyTo(File(out, "assets/aiostreams/aiostreams-server.zip"), overwrite = true)
        val abis = manifest["abis"] as Map<*, *>
        for ((abi, files) in abis) {
            files as Map<*, *>
            // An ABI without Node or the engine can't run it; the app then reports it unavailable.
            if (programs.take(2).any { it !in files }) continue
            for (program in programs) {
                val entry = files[program] as? Map<*, *> ?: continue
                fetch(entry, File(cache, entry["name"] as String))
                    .copyTo(File(out, "jniLibs/$abi/$program"), overwrite = true)
            }
        }
    }
}

tasks.matching { it.name.startsWith("preFull") && it.name.endsWith("Build") }.configureEach {
    dependsOn(prepare)
}
