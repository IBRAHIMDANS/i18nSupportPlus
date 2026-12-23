package com.ibrahimdans.i18n.plugin.ide.browser

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest

/**
 * Where the development server of a project reads how to reach the IDE: its port and the token asked
 * with every request. One file per project, in the user's home and not in the project: it can then
 * never be committed. Named after the project's path, so that a server started in a folder finds it
 * by trying that folder and those above; the port in it spares looking for the IDE when several run.
 */
internal class BrowserLinkFile(private val directory: Path = Path.of(System.getProperty("user.home"), ".i18n-support-plus")) {

    fun of(projectPath: String): Path = directory.resolve(nameOf(projectPath))

    /** Readable by the user alone where the file system says so. Put in place whole, never read half-written. */
    @Throws(IOException::class)
    fun write(projectPath: String, port: Int, token: String) {
        Files.createDirectories(directory)
        val posix = directory.fileSystem.supportedFileAttributeViews().contains("posix")
        val draft =
            if (posix) Files.createTempFile(directory, "link", ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
            else Files.createTempFile(directory, "link", ".tmp")
        val content = JsonObject().apply {
            addProperty("version", 1)
            addProperty("project", projectPath)
            addProperty("port", port)
            addProperty("token", token)
        }
        Files.writeString(draft, content.toString())
        Files.move(draft, of(projectPath), StandardCopyOption.REPLACE_EXISTING)
    }

    /** Deletes the file of [projectPath] when it still holds [token]: another IDE may have opened the project since. */
    fun remove(projectPath: String, token: String) {
        val file = of(projectPath)
        val held = runCatching { JsonParser.parseString(Files.readString(file)).asJsonObject["token"].asString }.getOrNull()
        if (held == token) runCatching { Files.deleteIfExists(file) }
    }

    companion object {
        /** The start of the SHA-256 of the path, in hexadecimal: what a script computes the same way. */
        fun nameOf(projectPath: String): String =
            MessageDigest.getInstance("SHA-256").digest(projectPath.toByteArray()).take(16).joinToString("") { "%02x".format(it) } + ".json"
    }
}
