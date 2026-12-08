package com.z2846852.mydev

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertTrue
import org.junit.Test

class KitPackageVisibilityTest {
    @Test fun everyExternalDistributionHostIsVisibleToPackageManager() {
        val app = listOf(File("."), File("app")).first { File(it, "src/main/AndroidManifest.xml").isFile }
        val config = File(app, "build.gradle").readText()
        val ownPackage = checkNotNull(Regex("""\bapplicationId\s+'([^']+)'""").find(config)).groupValues[1]
        val source = File(app, "src/main/java/com/z2846852/mydev/KitAuto.kt").readText()
        val packages = Regex("""\bHost\("[^"]+",\s*"[^"]+",\s*"([^"]+)"\)""")
            .findAll(source).map { it.groupValues[1] }.toSet()
        assertTrue("Kit host package declarations were not found", ownPackage in packages && packages.size > 1)
        val manifest = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File(app, "src/main/AndroidManifest.xml"))
        val queries = manifest.getElementsByTagName("queries").item(0).childNodes
        val declared = (0 until queries.length).map { queries.item(it) }
            .filterIsInstance<org.w3c.dom.Element>().filter { it.tagName == "package" }
            .map { it.getAttributeNS("http://schemas.android.com/apk/res/android", "name") }.toSet()
        val missing = packages - ownPackage - declared
        assertTrue("Missing Android package visibility declarations: $missing", missing.isEmpty())
    }
}
