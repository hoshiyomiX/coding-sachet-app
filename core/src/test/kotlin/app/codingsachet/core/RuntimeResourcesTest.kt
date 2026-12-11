package app.codingsachet.core

import kotlin.test.*

class RuntimeResourcesTest {
    private fun fixture(): String = """{
      "schemaVersion":2,"abi":"arm64-v8a","recipeVersion":"configured-rootfs-v1",
      "codexBinary":"codex-aarch64-unknown-linux-musl",
      "bundleId":"c5368f954b7d9f979191aed2d06d926484d6ca2d57078618edc546783f219392",
      "resources":[${listOf("rootfs.bin", "codex.bin", "code-mode-host.bin").joinToString(",") {
          """{"name":"$it","sha256":"${"1".repeat(64)}","sizeBytes":3,"expandedBytes":10,"url":"https://example.com/$it"}"""
      }}],
      "nativeLibraries":[${listOf("libproot.so", "libproot-loader.so", "libtalloc.so", "libandroid-shmem.so").joinToString(",") {
          """{"name":"$it","sha256":"${"2".repeat(64)}"}"""
      }}],
      "requiredPaths":["usr/bin/git","usr/bin/curl","usr/bin/python3","usr/bin/rg","usr/bin/patch","usr/bin/bwrap","etc/ssl/certs/ca-certificates.crt","usr/share/coding-sachet/packages.json","var/lib/dpkg/status"]
    }"""

    @Test fun parsesPinnedApkManifestAndChecksIdentity() {
        val manifest = RuntimeManifest.parse(fixture(), "arm64-v8a")
        assertEquals(3, manifest.resources.size)
        assertEquals(30L, manifest.resources.sumOf { it.expandedBytes })
        assertFails { RuntimeManifest.parse(fixture(), "x86_64") }
        assertFails { RuntimeManifest.parse(fixture().replace("c5368f", "d5368f"), "arm64-v8a") }
    }

    @Test fun rejectsUnsupportedAndUnsafeManifestInputs() {
        val cases = listOf(
            "\"schemaVersion\":2" to "\"schemaVersion\":1",
            "arm64-v8a" to "mips",
            "rootfs.bin" to "../rootfs.bin",
            "https://" to "http://",
            "https://example.com" to "https://user:secret@example.com",
            "\"sizeBytes\":3" to "\"sizeBytes\":-1",
            "\"sizeBytes\":3" to "\"sizeBytes\":0",
            "\"sizeBytes\":3" to "\"sizeBytes\":9223372036854775808",
            "\"expandedBytes\":10" to "\"expandedBytes\":-1",
            "\"expandedBytes\":10" to "\"expandedBytes\":9223372036854775807",
            "usr/bin/git" to "/usr/bin/git",
            "usr/bin/git" to "usr/../bin/git",
            "codex-aarch64-unknown-linux-musl" to "codex-x86_64-unknown-linux-musl",
            "1".repeat(64) to "g".repeat(64),
        )
        for ((from, to) in cases) assertFails("accepted $to") {
            RuntimeManifest.parse(fixture().replace(from, to), "arm64-v8a")
        }
        assertFails { RuntimeManifest.parse(fixture().replace("\"schemaVersion\":2", "\"schemaVersion\":2,\"unexpected\":true"), "arm64-v8a") }
    }
}
