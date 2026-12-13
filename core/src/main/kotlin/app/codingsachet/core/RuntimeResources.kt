package app.codingsachet.core

import java.net.URI
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable data class RuntimeResource(val name: String, val sha256: String, val sizeBytes: Long, val expandedBytes: Long, val url: String) {
    init {
        require(name in setOf("rootfs.bin", "codex.bin", "code-mode-host.bin")) { "Nama resource tidak valid" }
        require(sha256.matches(Regex("[0-9a-f]{64}"))) { "Digest resource tidak valid" }
        require(sizeBytes > 0 && expandedBytes > 0) { "Ukuran resource tidak valid" }
        val uri = URI(url)
        require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.fragment == null) { "URL resource harus HTTPS" }
    }
}

@Serializable data class RuntimeNativeLibrary(val name: String, val sha256: String)

@Serializable data class RuntimeManifest(
    val schemaVersion: Int, val abi: String, val recipeVersion: String, val codexBinary: String,
    val resources: List<RuntimeResource>, val nativeLibraries: List<RuntimeNativeLibrary>,
    val requiredPaths: List<String>, val bundleId: String,
) {
    init {
        require(schemaVersion == 2 && abi in setOf("arm64-v8a", "x86_64")) { "Schema/ABI runtime tidak didukung" }
        require(recipeVersion == "configured-rootfs-v2") { "Recipe runtime tidak didukung" }
        val arch = if (abi == "arm64-v8a") "aarch64" else "x86_64"
        require(codexBinary == "codex-$arch-unknown-linux-musl")
        require(resources.size == 3 && resources.map { it.name }.toSet() == setOf("rootfs.bin", "codex.bin", "code-mode-host.bin"))
        require(nativeLibraries.size == 4 && nativeLibraries.map { it.name }.toSet() == setOf("libproot.so", "libproot-loader.so", "libtalloc.so", "libandroid-shmem.so"))
        require(nativeLibraries.all { it.sha256.matches(Regex("[0-9a-f]{64}")) })
        val paths = setOf("usr/bin/git", "usr/bin/curl", "usr/bin/python3", "usr/bin/rg", "usr/bin/patch", "usr/bin/bwrap",
            "usr/bin/env", "usr/bin/node", "usr/bin/npm", "usr/bin/npx", "usr/lib/node_modules/npm/package.json",
            "usr/share/doc/node/LICENSE", "usr/lib/coding-sachet/probe.py", "usr/lib/coding-sachet/mcp/research.py", "usr/lib/coding-sachet/mcp/browser.py",
            "etc/ssl/certs/ca-certificates.crt", "usr/share/coding-sachet/packages.json", "var/lib/dpkg/status")
        require(requiredPaths.size == paths.size && requiredPaths.toSet() == paths)
        resources.fold(0L) { sum, resource -> Math.addExact(sum, resource.sizeBytes) }
        resources.fold(0L) { sum, resource -> Math.addExact(sum, resource.expandedBytes) }
        val identity = buildJsonObject {
            put("abi", abi)
            put("nativeLibraries", buildJsonObject { nativeLibraries.sortedBy { it.name }.forEach { put(it.name, it.sha256) } })
            put("recipeVersion", recipeVersion)
            put("resources", buildJsonObject { resources.sortedBy { it.name }.forEach { put(it.name, it.sha256) } })
        }.toString()
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        require(bundleId == digest) { "Identitas bundle runtime tidak sesuai" }
    }

    companion object {
        fun parse(text: String, expectedAbi: String): RuntimeManifest = Json.decodeFromString<RuntimeManifest>(text).also {
            require(it.abi == expectedAbi) { "ABI manifest tidak sesuai APK" }
        }
    }
}
