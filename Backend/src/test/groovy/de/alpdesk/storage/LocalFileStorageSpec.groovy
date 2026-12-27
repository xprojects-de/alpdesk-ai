package de.alpdesk.storage

import spock.lang.Requires
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

/**
 * Deleting everything below a prefix - a tenant's files when the tenant is deleted. Nobody can ask for it a second
 * time (the tenant is gone), so one path that cannot be removed must not keep the others.
 */
class LocalFileStorageSpec extends Specification {

    @TempDir
    Path root

    // root may delete from a read-only directory, so the case cannot be built
    @Requires({ System.getProperty("user.name") != "root" })
    def "a file that cannot be deleted does not keep the other files below the prefix"() {
        given:
        def storage = new LocalFileStorage(root.toString())
        storage.put("tenants/1/chat/a/file", "Eins".bytes, "text/plain")
        storage.put("tenants/1/documents/7/file", "Zwei".bytes, "text/plain")
        storage.put("tenants/1/logo/file", "Drei".bytes, "text/plain")
        def locked = root.resolve("tenants/1/documents/7")
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("r-xr-xr-x"))

        when:
        storage.deleteAll("tenants/1/")

        then:
        thrown(UncheckedIOException)
        Files.exists(locked.resolve("file"))
        !Files.exists(root.resolve("tenants/1/chat"))
        !Files.exists(root.resolve("tenants/1/logo"))

        cleanup:
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwxr-xr-x"))
    }

    def "everything below the prefix is deleted, nothing beside it"() {
        given:
        def storage = new LocalFileStorage(root.toString())
        storage.put("tenants/1/chat/a/file", "Eins".bytes, "text/plain")
        storage.put("tenants/2/chat/b/file", "Zwei".bytes, "text/plain")

        when:
        storage.deleteAll("tenants/1/")

        then:
        !Files.exists(root.resolve("tenants/1"))
        Files.exists(root.resolve("tenants/2/chat/b/file"))
    }
}
