/*
 * Copyright 2026 Red Hat
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.apicurio.registry.rest.v3.impl;

import io.apicurio.registry.storage.importing.ImportExportConfigProperties;
import jakarta.ws.rs.BadRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for AdminResourceImpl.
 */
class AdminResourceImplTest {

    /**
     * The import unpacks the uploaded zip through IoUtil.unpackToDisk, which rejects archives that
     * exceed the configured limits. That rejection fires on untrusted input, so the ZipInputStream
     * still needs to be closed when it happens, otherwise it leaks along with its Inflater.
     */
    @Test
    void testImportData_ClosesZipStreamWhenEntryLimitExceeded(@TempDir Path workDir) throws Exception {
        ImportExportConfigProperties props = new ImportExportConfigProperties();
        props.workDir = workDir.toString();
        props.zipMaxEntrySize = 1024;
        props.zipMaxTotalSize = 1024;
        props.zipMaxEntryCount = 1;

        AdminResourceImpl resource = new AdminResourceImpl();
        resource.importExportProps = props;

        CloseTrackingInputStream data = new CloseTrackingInputStream(
                new ByteArrayInputStream(zipWithTwoEntries()));

        // When: the archive holds more entries than the configured limit allows
        assertThrows(BadRequestException.class, () -> resource.importData(null, null, false, data));

        // Then: the ZipInputStream, and with it the uploaded stream, was still closed
        assertTrue(data.closed, "Expected the ZipInputStream to be closed after a rejected import");
    }

    /**
     * The import work directory is created before extraction starts, but the previous code only
     * cleaned it up after a successful unpack. A rejected archive (e.g. one that trips the entry
     * count limit) must not leave its "apicurio-import_*" work directory behind.
     */
    @Test
    void testImportData_CleansUpWorkDirWhenExtractionFails(@TempDir Path workDir) throws Exception {
        ImportExportConfigProperties props = new ImportExportConfigProperties();
        props.workDir = workDir.toString();
        props.zipMaxEntrySize = 1024;
        props.zipMaxTotalSize = 1024;
        props.zipMaxEntryCount = 1;

        AdminResourceImpl resource = new AdminResourceImpl();
        resource.importExportProps = props;

        ByteArrayInputStream data = new ByteArrayInputStream(zipWithTwoEntries());

        // When: the archive holds more entries than the configured limit allows
        assertThrows(BadRequestException.class, () -> resource.importData(null, null, false, data));

        // Then: no "apicurio-import_*" work directory was left behind in the import work directory
        try (Stream<Path> entries = Files.list(workDir)) {
            assertTrue(entries.findAny().isEmpty(),
                    "Expected no leftover temp directories in the import work directory after a rejected import");
        }
    }

    /**
     * A ZIP with no manifest entry unpacks successfully, but EntityReader.createEntityIndex()
     * throws a plain RuntimeException("No manifest found") when it later tries to read entities.
     * That must surface as the existing 400 "missing Manifest file" response, not escape as an
     * unhandled 500, and the work directory must still be cleaned up.
     */
    @Test
    void testImportData_RejectsZipWithoutManifestAsBadRequest(@TempDir Path workDir) throws Exception {
        ImportExportConfigProperties props = new ImportExportConfigProperties();
        props.workDir = workDir.toString();
        props.zipMaxEntrySize = 1024;
        props.zipMaxTotalSize = 1024;
        props.zipMaxEntryCount = 10;

        AdminResourceImpl resource = new AdminResourceImpl();
        resource.importExportProps = props;

        ByteArrayInputStream data = new ByteArrayInputStream(emptyZip());

        // When: the archive has no manifest entry at all
        BadRequestException exception = assertThrows(BadRequestException.class,
                () -> resource.importData(null, null, false, data));

        // Then: it is reported as the existing "missing Manifest file" 400, not a raw 500
        assertEquals("Invalid import file: missing Manifest file", exception.getMessage());

        // And: no "apicurio-import_*" work directory was left behind
        try (Stream<Path> entries = Files.list(workDir)) {
            assertTrue(entries.findAny().isEmpty(),
                    "Expected no leftover temp directories after a manifest-less import is rejected");
        }
    }

    /**
     * A manifest entry that exists but can't be parsed must be reported distinctly from a
     * missing manifest: EntityReader.createEntityIndex() wraps the parse IOException as the
     * cause of its RuntimeException, so the error must not claim the file is absent.
     */
    @Test
    void testImportData_RejectsMalformedManifestAsBadRequest(@TempDir Path workDir) throws Exception {
        ImportExportConfigProperties props = new ImportExportConfigProperties();
        props.workDir = workDir.toString();
        props.zipMaxEntrySize = 1024;
        props.zipMaxTotalSize = 1024;
        props.zipMaxEntryCount = 10;

        AdminResourceImpl resource = new AdminResourceImpl();
        resource.importExportProps = props;

        ByteArrayInputStream data = new ByteArrayInputStream(zipWithMalformedManifest());

        // When: the manifest entry exists but is not valid JSON
        BadRequestException exception = assertThrows(BadRequestException.class,
                () -> resource.importData(null, null, false, data));

        // Then: it is reported as corrupt, not as missing
        assertEquals("Invalid import file: the Manifest file could not be read", exception.getMessage());

        // And: no "apicurio-import_*" work directory was left behind
        try (Stream<Path> entries = Files.list(workDir)) {
            assertTrue(entries.findAny().isEmpty(),
                    "Expected no leftover temp directories after a malformed-manifest import is rejected");
        }
    }

    /**
     * A ZIP entry whose name contains characters rejected by the host filesystem (for example,
     * a NUL byte on POSIX or ':' on Windows) triggers InvalidPathException inside Path.resolve.
     * It must surface as 400 BadRequestException (not 500), close the stream, and clean up the
     * "apicurio-import_*" work directory.
     */
    @Test
    void testImportData_RejectsInvalidPathEntryAsBadRequestAndCleansUpWorkDir(@TempDir Path workDir)
            throws Exception {
        ImportExportConfigProperties props = new ImportExportConfigProperties();
        props.workDir = workDir.toString();
        props.zipMaxEntrySize = 1024;
        props.zipMaxTotalSize = 1024;
        props.zipMaxEntryCount = 10;

        AdminResourceImpl resource = new AdminResourceImpl();
        resource.importExportProps = props;

        CloseTrackingInputStream data = new CloseTrackingInputStream(
                new ByteArrayInputStream(zipWithEntryName("invalid\u0000entry.json")));

        BadRequestException exception = assertThrows(BadRequestException.class,
                () -> resource.importData(null, null, false, data));

        assertTrue(exception.getMessage().startsWith("Error importing data: Invalid ZIP entry:"));
        assertTrue(data.closed, "Expected the ZipInputStream to be closed after an invalid-path import");
        try (Stream<Path> entries = Files.list(workDir)) {
            assertTrue(entries.findAny().isEmpty(),
                    "Expected no leftover temp directories after an invalid-path import is rejected");
        }
    }

    private static byte[] zipWithEntryName(String entryName) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            zip.putNextEntry(new ZipEntry(entryName));
            zip.write("{}".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    private static byte[] emptyZip() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            // No entries: unpacks to an empty directory, so EntityReader finds no manifest.
        }
        return bytes.toByteArray();
    }

    private static byte[] zipWithMalformedManifest() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            zip.putNextEntry(new ZipEntry("manifest.Manifest.json"));
            zip.write("{not json".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    private static byte[] zipWithTwoEntries() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            for (String name : new String[] { "first.json", "second.json" }) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write("{}".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static class CloseTrackingInputStream extends FilterInputStream {

        boolean closed;

        CloseTrackingInputStream(InputStream in) {
            super(in);
        }

        @Override
        public void close() throws IOException {
            closed = true;
            super.close();
        }
    }
}