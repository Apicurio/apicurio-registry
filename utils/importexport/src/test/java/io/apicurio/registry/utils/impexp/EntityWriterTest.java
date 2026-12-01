package io.apicurio.registry.utils.impexp;

import io.apicurio.registry.utils.IoUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Date;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class EntityWriterTest {

    @TempDir
    Path unpackDir;

    @Test
    void v3ManifestEntryNameAvoidsColonsAndRoundTrips() throws IOException {
        ManifestEntity manifest = new ManifestEntity();
        manifest.systemVersion = "3.4.0-SNAPSHOT";
        manifest.exportVersion = "3.0";
        manifest.exportedBy = "tester";
        manifest.exportedOn = Date.from(Instant.parse("2026-12-01T14:32:03.804Z"));

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(baos, StandardCharsets.UTF_8)) {
            new io.apicurio.registry.utils.impexp.v3.EntityWriter(zip).writeEntity(manifest);
        }

        assertManifestZipRoundTrips(baos.toByteArray(), "manifest-2026-12-01T14-32-03.804Z.Manifest.json",
                "3.4.0-SNAPSHOT", manifest.exportedOn, unpackDir.resolve("v3"));
    }

    @Test
    void v2ManifestEntryNameAvoidsColonsAndRoundTrips() throws IOException {
        ManifestEntity manifest = new ManifestEntity();
        manifest.systemVersion = "2.6.0.Final";
        manifest.exportVersion = "2.0";
        manifest.exportedBy = "tester";
        manifest.exportedOn = Date.from(Instant.parse("2026-12-01T14:32:03.804Z"));

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(baos, StandardCharsets.UTF_8)) {
            new io.apicurio.registry.utils.impexp.v2.EntityWriter(zip).writeEntity(manifest);
        }

        assertManifestZipRoundTrips(baos.toByteArray(), "manifest-2026-12-01T14-32-03.804Z.Manifest.json",
                "2.6.0.Final", manifest.exportedOn, unpackDir.resolve("v2"));
    }

    private void assertManifestZipRoundTrips(byte[] zipBytes, String expectedEntryName,
            String expectedSystemVersion, Date expectedExportedOn, Path targetDir) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8)) {
            ZipEntry entry = zip.getNextEntry();
            assertNotNull(entry);
            assertEquals(expectedEntryName, entry.getName());
            assertFalse(entry.getName().contains(":"));
            assertNull(zip.getNextEntry());
        }

        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8)) {
            IoUtil.unpackToDisk(zip, targetDir, 1024 * 1024, 1024 * 1024, 10);
        }

        EntityReader reader = new EntityReader(targetDir);
        Entity read = reader.readNextEntity();
        ManifestEntity readManifest = assertInstanceOf(ManifestEntity.class, read);
        assertEquals(expectedSystemVersion, readManifest.systemVersion);
        assertEquals(expectedExportedOn, readManifest.exportedOn);
        assertNull(reader.readNextEntity());
    }
}
