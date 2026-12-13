package app.codingsachet.core

import java.io.File
import java.nio.file.Files
import kotlin.test.*

class WorkspaceDependenciesTest {
    private fun fixture(test: (Workspace, File, File) -> Unit) {
        val root = Files.createTempDirectory("dependencies").toFile().canonicalFile
        try {
            val snapshots = root.resolve("snapshots")
            val workspace = Workspace(root.resolve("projects"), snapshots)
            test(workspace, workspace.project("demo"), snapshots)
        } finally { root.deleteRecursively() }
    }

    private fun File.put(path: String) = resolve(path).apply { parentFile!!.mkdirs(); writeText("original") }

    @Test fun largeMonorepoTracksSourcesBuildAndLockfilesOnly() = fixture { w, project, snapshots ->
        val tracked = setOf("package.json", "package-lock.json", "apps/web/src/main.js", "apps/web/vite.config.js",
            "apps/web/dist/index.html", "node_modules_backup/file", "my_node_modules/file", "docs/node_modules")
        tracked.forEach { project.put(it) }
        val dep = project.put("apps/web/node_modules/pkg/index.js")
        repeat(20_001) { check(dep.parentFile!!.resolve("$it").createNewFile()) }
        project.put("node_modules/root/index.js")
        assertEquals(tracked, w.files("demo").toSet())
        assertEquals(tracked, w.hashes("demo").keys)
        val id = w.snapshot("demo")
        assertFalse(snapshots.resolve("$id/files/apps/web/node_modules").exists())
        val lock = project.resolve("package-lock.json")
        lock.writeText("updated")
        project.resolve("apps/web/src/main.js").delete()
        w.saveBaseline("demo", id, w.hashes("demo"))
        dep.writeText("installed")
        val added = project.put("apps/new/node_modules/new.js")
        assertEquals(listOf("apps/web/src/main.js", "package-lock.json"), w.changes("demo", id).map { it.path })
        val after = w.loadBaseline("demo", id)
        lock.writeText("manual")
        assertFails { w.restore("demo", id, after) }
        lock.writeText("updated")
        w.restore("demo", id, after)
        tracked.forEach { assertEquals("original", project.resolve(it).readText()) }
        assertEquals(1, w.cleanupSnapshots(emptySet()))
        assertEquals("installed", dep.readText()); assertTrue(added.exists())
    }

    @Test fun replacementOfDependencyAncestorFailsBeforeAnyMutation() = fixture { w, project, _ ->
        val entry = project.put("entry")
        val id = w.snapshot("demo")
        entry.delete()
        val dep = project.put("entry/app/node_modules/index.js")
        val extra = project.put("extra")
        val error = assertFails { w.restore("demo", id, w.hashes("demo")) }
        assertContains(error.message.orEmpty(), "node_modules")
        assertTrue(extra.exists()); assertTrue(dep.exists())
    }

    @Test fun symlinkToExcludedTreeCannotReplaceSource() = fixture { w, project, _ ->
        val source = project.put("src/main.js")
        val dep = project.put("node_modules/main.js")
        val id = w.snapshot("demo")
        source.delete(); source.parentFile!!.delete()
        Files.createSymbolicLink(source.parentFile!!.toPath(), dep.parentFile!!.toPath())
        val extra = project.put("extra")
        assertFails { w.restore("demo", id, w.hashes("demo")) }
        assertTrue(extra.exists()); assertTrue(dep.exists())
    }

    @Test fun legacySourceOnlySnapshotPreservesLaterInstall() = fixture { w, project, snapshots ->
        val source = project.put("source")
        val id = w.snapshot("demo")
        snapshots.resolve("$id/rules-version").delete()
        source.writeText("updated")
        val after = w.hashes("demo")
        val dep = project.put("node_modules/pkg/index.js")
        w.restore("demo", id, after)
        assertTrue(dep.exists()); assertEquals("original", source.readText())
    }

    @Test fun legacyDependencyManifestOrBaselineBlocksUndoBeforeMutation() = fixture { w, project, snapshots ->
        val source = project.put("source")
        val id = w.snapshot("demo")
        val dir = snapshots.resolve(id)
        dir.resolve("rules-version").delete()
        source.writeText("updated")
        val after = w.hashes("demo")
        val path = "app/node_modules/file"
        val dep = project.put(path)
        val legacyAfter = after + (path to after.getValue("source"))
        dep.writeText("updated")
        assertContains(assertFails { w.restore("demo", id, legacyAfter) }.message.orEmpty(), "node_modules")
        dir.put("files/$path")
        dir.resolve("manifest.json").writeText("""["source","$path"]""")
        assertEquals(listOf("source"), w.changes("demo", id).map { it.path })
        assertContains(assertFails { w.restore("demo", id, after) }.message.orEmpty(), "node_modules")
        assertEquals("updated", source.readText()); assertEquals("updated", dep.readText())
    }

    @Test fun unknownSnapshotRulesPreventRestore() = fixture { w, project, snapshots ->
        val source = project.put("source")
        val id = w.snapshot("demo")
        val version = snapshots.resolve("$id/rules-version")
        assertTrue(version.isFile)
        version.writeText("999")
        source.writeText("updated")
        assertFails { w.restore("demo", id, w.hashes("demo")) }
        assertEquals("updated", source.readText())
    }
}
