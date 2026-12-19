package dev.updraft.android

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Document
import org.w3c.dom.Element

/** The merged manifest of the variant under test (path given by the build as a system property) and the sources of the module. */
object ManifestSupport {
    const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

    fun parse(file: File): Document {
        val f = DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = true
        return f.newDocumentBuilder().parse(file)
    }

    fun merged(): Document {
        val path = System.getProperty("updraft.mergedManifest")
        check(path != null) { "updraft.mergedManifest is not set: run the tests through Gradle" }
        return parse(File(path))
    }

    /** `app/src/main/res/xml/<name>.xml`, relative to the module directory Gradle runs unit tests in. */
    fun resXml(name: String): Document = parse(File("src/main/res/xml/$name.xml"))

    fun Element.attr(name: String): String? = if (hasAttributeNS(ANDROID_NS, name)) getAttributeNS(ANDROID_NS, name) else null

    fun Document.elements(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    fun Element.children(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }
}
