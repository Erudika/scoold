/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 * Licensed under the Apache License, Version 2.0.
 */
package com.erudika.scoold.utils;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.boot.servlet.autoconfigure.MultipartProperties;
import org.springframework.util.unit.DataSize;
import static org.junit.Assert.*;

public class ImportArchiveTest {
	private Path data;
	private ImportArchive.Limits defaults;
	private int batchSize = 100;
	private final Map<String, Long> overrides = new java.util.HashMap<>();

	@Before
	public void setUp() throws Exception {
		data = Files.createTempDirectory("scoold-import-test-");
		MultipartProperties multipart = new MultipartProperties();
		multipart.setLocation(data.toString());
		multipart.setMaxFileSize(DataSize.ofMegabytes(1536));
		multipart.setMaxRequestSize(DataSize.ofMegabytes(1540));
		defaults = ImportArchive.Limits.from(multipart);
	}

	@After
	public void tearDown() throws Exception {
		try (var children = Files.list(data)) {
			assertEquals("staging files must be removed", 0, children.count());
		}
		Files.delete(data);
	}

	private long limit(String name, long defaultValue) {
		return overrides.getOrDefault(name, defaultValue);
	}

	private ImportArchive.Limits limits() {
		return new ImportArchive.Limits(
				limit("sourceBytes", defaults.maxSourceBytes()),
				limit("entryBytes", defaults.maxExpandedEntryBytes()),
				limit("totalBytes", defaults.maxExpandedTotalBytes()),
				limit("zipEntries", defaults.maxZipEntries()),
				limit("jsonObjects", defaults.maxJsonObjects()),
				limit("objectBytes", defaults.maxObjectBytes()),
				limit("batchBytes", defaults.maxBatchBytes()),
				limit("durationSeconds", defaults.maxDurationSeconds()),
				limit("mappingEntries", defaults.maxMappingEntries()),
				limit("mappingBytes", defaults.maxMappingBytes()),
				limit("centralBytes", defaults.maxCentralBytes()), data);
	}

	private ImportArchive open(byte[] bytes, boolean zipped) throws IOException {
		return new ImportArchive(new ByteArrayInputStream(bytes), zipped, batchSize, limits(), System::nanoTime);
	}

	private byte[] zip(String... values) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			for (int i = 0; i < values.length; i++) {
				zip.putNextEntry(new ZipEntry(i + ".json"));
				zip.write(values[i].getBytes(StandardCharsets.UTF_8));
				zip.closeEntry();
			}
		}
		return bytes.toByteArray();
	}

	@Test
	public void enforcesCompressedSizeEvenWithoutContentLength() throws Exception {
		overrides.put("sourceBytes", 2L);
		try (ImportArchive archive = open("[]".getBytes(StandardCharsets.UTF_8), false)) {
			archive.read("backup.json", (name, input) -> archive.json(input, batch -> fail()));
		}
		assertEquals(413, assertThrows(ImportArchive.Rejected.class,
				() -> open("[ ]".getBytes(StandardCharsets.UTF_8), false)).getStatus());
	}

	@Test
	public void limitsExpandedBytesIncludingDiscardedEntries() throws Exception {
		overrides.put("entryBytes", 2L);
		try (ImportArchive archive = open(zip("[]"), true)) {
			archive.read("backup.zip", (name, input) -> { });
		}
		try (ImportArchive archive = open(zip("[ ]"), true)) {
			assertEquals(413, assertThrows(ImportArchive.Rejected.class,
					() -> archive.read("backup.zip", (name, input) -> { })).getStatus());
		}
	}

	@Test
	public void limitsTotalExpandedBytesAcrossEntries() throws Exception {
		overrides.put("totalBytes", 3L);
		try (ImportArchive archive = open(zip("[]", "[]"), true)) {
			assertThrows(ImportArchive.Rejected.class,
					() -> archive.read("backup.zip", (name, input) -> { }));
		}
	}

	@Test
	public void limitsEntryCountBeforeProcessing() throws Exception {
		overrides.put("zipEntries", 1L);
		assertThrows(ImportArchive.Rejected.class, () -> open(zip("[]", "[]"), true));
	}

	@Test
	public void rejectsIncompleteOrInvalidZipAndEmptyArchives() throws Exception {
		byte[] full = zip("[]");
		assertThrows(IOException.class, () -> open(Arrays.copyOf(full, full.length - 22), true));
		assertThrows(IOException.class, () -> open("not zip".getBytes(StandardCharsets.UTF_8), true));
		assertThrows(IOException.class, () -> open(zip(), true));
	}

	@Test
	public void boundsCentralDirectoryBeforeOpeningZipFile() throws Exception {
		overrides.put("centralBytes", 1L);
		assertThrows(ImportArchive.Rejected.class, () -> open(zip("[]"), true));
	}

	@Test
	public void streamsBoundedBatchesAndCountsObjectsAcrossEntries() throws Exception {
		batchSize = 2;
		List<Integer> sizes = new ArrayList<>();
		try (ImportArchive archive = open(zip("[{}, {}, {}]", "[{}]"), true)) {
			archive.read("backup.zip", (name, input) -> archive.json(input, batch -> sizes.add(batch.size())));
		}
		assertEquals(List.of(2, 1, 1), sizes);
		overrides.put("jsonObjects", 1L);
		try (ImportArchive archive = open(zip("[{}]", "[{}]"), true)) {
			assertThrows(ImportArchive.Rejected.class,
					() -> archive.read("backup.zip", (name, input) -> archive.json(input, batch -> { })));
		}
	}

	@Test
	public void limitsUtf8ObjectBytesAtExactBoundary() throws Exception {
		String object = "{\"name\":\"é\"}";
		int length = object.getBytes(StandardCharsets.UTF_8).length;
		overrides.put("objectBytes", (long) length);
		try (ImportArchive archive = open(zip("[" + object + "]"), true)) {
			archive.read("backup.zip", (name, input) -> archive.json(input, batch -> assertEquals(1, batch.size())));
		}
		overrides.put("objectBytes", (long) length - 1);
		try (ImportArchive archive = open(zip("[" + object + "]"), true)) {
			assertThrows(ImportArchive.Rejected.class,
					() -> archive.read("backup.zip", (name, input) -> archive.json(input, batch -> fail())));
		}
	}

	@Test
	public void flushesByteBoundedBatches() throws Exception {
		overrides.put("batchBytes", 3L);
		List<Integer> sizes = new ArrayList<>();
		try (ImportArchive archive = open(zip("[{},{}]"), true)) {
			archive.read("backup.zip", (name, input) -> archive.json(input, batch -> sizes.add(batch.size())));
		}
		assertEquals(List.of(1, 1), sizes);
	}

	@Test
	public void rejectsMalformedJsonRootsAndTrailingValues() throws Exception {
		for (String json : new String[]{"{}", "[null]", "[1]", "[] {}", "[", "[{}"}) {
			try (ImportArchive archive = open(zip(json), true)) {
				assertThrows(IOException.class,
						() -> archive.read("backup.zip", (name, input) -> archive.json(input, batch -> { })));
			}
		}
	}

	@Test
	public void limitsNestingAndTokenCounts() throws Exception {
		for (String json : List.of("[{\"v\":" + "[".repeat(130) + "0" + "]".repeat(130) + "}]",
				"[{\"v\":[" + "0,".repeat(17000) + "0]}]")) {
			try (ImportArchive archive = open(zip(json), true)) {
				assertThrows(IOException.class,
						() -> archive.read("backup.zip", (name, input) -> archive.json(input, batch -> fail())));
			}
		}
	}

	@Test
	public void rejectsConcurrentImportsAndReleasesCapacityAfterFailure() throws Exception {
		try (ImportArchive first = open(zip("[]"), true)) {
			assertEquals(429, assertThrows(ImportArchive.Rejected.class,
					() -> open(zip("[]"), true)).getStatus());
		}
		assertThrows(IOException.class, () -> open(new byte[0], true));
		try (ImportArchive next = open(zip("[]"), true)) {
			next.check();
		}
	}

	@Test
	public void rejectsInvalidLimitsWithoutHoldingCapacity() throws Exception {
		overrides.put("objectBytes", 0L);
		assertThrows(IllegalArgumentException.class, () -> open(zip("[]"), true));
		overrides.put("objectBytes", 64L);
		try (ImportArchive next = open(zip("[]"), true)) {
			next.check();
		}
	}

	@Test
	public void stagesBinaryWithoutWholeBodyReads() throws Exception {
		try (ImportArchive archive = open(zip("[]"), true)) {
			InputStream input = new ByteArrayInputStream(new byte[]{1, 2, 3}) {
				@Override
				public byte[] readAllBytes() {
					throw new AssertionError("Do not buffer binary imports.");
				}
			};
			archive.binary(input, (staged, size) -> {
				assertEquals(3L, size);
				assertArrayEquals(new byte[]{1, 2, 3}, staged.readAllBytes());
			});
		}
	}

	@Test
	public void boundsRetainedStackOverflowMappings() throws Exception {
		overrides.put("mappingEntries", 1L);
		try (ImportArchive archive = open(zip("[]"), true)) {
			Map<String, String> map = archive.mapping();
			map.put("one", "value");
			map.put("one", "replacement");
			assertThrows(java.io.UncheckedIOException.class, () -> map.put("two", "value"));
		}
	}

	@Test
	public void expiresDuringStagingAndParsingAndCleansUp() throws Exception {
		overrides.put("durationSeconds", 1L);
		var time = new java.util.concurrent.atomic.AtomicLong();
		byte[] body = zip("[]");
		assertEquals(408, assertThrows(ImportArchive.Rejected.class,
				() -> new ImportArchive(new ByteArrayInputStream(body), true, batchSize, limits(),
						() -> time.getAndAdd(1000000000L))).getStatus());
		time.set(0);
		try (ImportArchive archive = new ImportArchive(new ByteArrayInputStream(body), true,
				batchSize, limits(), time::get)) {
			time.set(1000000000L);
			assertEquals(408, assertThrows(ImportArchive.Rejected.class,
					() -> archive.read("backup.zip", (name, input) -> fail())).getStatus());
		}
	}

	@Test
	public void cleansStagedBinaryAfterStorageFailure() throws Exception {
		try (ImportArchive archive = open(zip("[]"), true)) {
			assertThrows(IOException.class, () -> archive.binary(new ByteArrayInputStream(new byte[]{1}), (input, size) -> {
				throw new IOException("storage failure");
			}));
		}
	}

	@Test
	public void boundsMappingBytesAsWellAsCount() throws Exception {
		overrides.put("mappingBytes", 16L);
		try (ImportArchive archive = open(zip("[]"), true)) {
			Map<String, String> map = archive.mapping();
			assertThrows(java.io.UncheckedIOException.class, () -> map.put("key", "x".repeat(32)));
		}
	}

	@Test
	public void rejectsTamperedCentralDirectoryAndAcceptsLongComments() throws Exception {
		byte[] body = zip("[]");
		var buffer = java.nio.ByteBuffer.wrap(body).order(java.nio.ByteOrder.LITTLE_ENDIAN);
		int offset = buffer.getInt(body.length - 22 + 16);
		body[offset + 3] ^= 1;
		assertThrows(IOException.class, () -> open(body, true));
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			zip.putNextEntry(new ZipEntry("backup.json"));
			zip.write("[]".getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
			zip.setComment("x".repeat(65535));
		}
		try (ImportArchive archive = open(bytes.toByteArray(), true)) {
			archive.read("backup.zip", (name, input) -> archive.json(input, batch -> fail()));
		}
	}

	@Test
	public void acceptsZip64DirectoryAndRejectsInvalidZip64Sizes() throws Exception {
		byte[] original = zip("[]");
		int end = original.length - 22;
		byte[] extended = Arrays.copyOf(original, original.length + 76);
		var source = java.nio.ByteBuffer.wrap(original).order(java.nio.ByteOrder.LITTLE_ENDIAN);
		var buffer = java.nio.ByteBuffer.wrap(extended).order(java.nio.ByteOrder.LITTLE_ENDIAN);
		buffer.putInt(end, 0x06064b50).putLong(end + 4, 44);
		buffer.putShort(end + 12, (short) 45).putShort(end + 14, (short) 45);
		buffer.putInt(end + 16, 0).putInt(end + 20, 0);
		buffer.putLong(end + 24, 1).putLong(end + 32, 1);
		buffer.putLong(end + 40, source.getInt(end + 12)).putLong(end + 48, source.getInt(end + 16));
		buffer.putInt(end + 56, 0x07064b50).putInt(end + 60, 0);
		buffer.putLong(end + 64, end).putInt(end + 72, 1);
		System.arraycopy(original, end, extended, end + 76, 22);
		buffer.putShort(end + 84, (short) -1).putShort(end + 86, (short) -1);
		buffer.putInt(end + 88, -1).putInt(end + 92, -1);
		try (ImportArchive archive = open(extended, true)) {
			archive.read("backup.zip", (name, input) -> archive.json(input, batch -> fail()));
		}
		buffer.putLong(end + 40, -1);
		assertThrows(IOException.class, () -> open(extended, true));
	}

	@Test
	public void derivesSourceLimitAndStagingFromMultipartSettings() {
		MultipartProperties multipart = new MultipartProperties();
		multipart.setMaxFileSize(DataSize.ofMegabytes(1536));
		multipart.setMaxRequestSize(DataSize.ofMegabytes(1540));
		multipart.setLocation(data.toString());
		assertEquals(1610612736L, ImportArchive.Limits.from(multipart).maxSourceBytes());
		assertEquals(data, ImportArchive.Limits.from(multipart).stagingBase());
		assertEquals(100000L, ImportArchive.Limits.from(multipart).maxZipEntries());
		assertEquals(20000000L, ImportArchive.Limits.from(multipart).maxJsonObjects());
		assertEquals(8L << 30, ImportArchive.Limits.from(multipart).maxExpandedTotalBytes());
		multipart.setMaxRequestSize(DataSize.ofBytes(123));
		assertEquals(123, ImportArchive.Limits.from(multipart).maxSourceBytes());
		multipart.setMaxFileSize(DataSize.ofBytes(-1));
		assertEquals(123, ImportArchive.Limits.from(multipart).maxSourceBytes());
		multipart.setMaxRequestSize(DataSize.ofBytes(-1));
		assertEquals(1610612736L, ImportArchive.Limits.from(multipart).maxSourceBytes());
		multipart.setMaxFileSize(DataSize.ofBytes(0));
		assertEquals(0, ImportArchive.Limits.from(multipart).maxSourceBytes());
		multipart.setLocation(" ");
		assertEquals(Path.of(System.getProperty("java.io.tmpdir")), ImportArchive.Limits.from(multipart).stagingBase());
	}

	@Test
	public void supportsMoreThan300000ObjectsSpreadAcrossJsonFiles() throws Exception {
		String[] files = new String[301];
		Arrays.fill(files, "[" + "{},".repeat(999) + "{}]");
		long[] count = {0};
		try (ImportArchive archive = open(zip(files), true)) {
			archive.read("backup.zip", (name, input) -> archive.json(input, batch -> {
				assertTrue(batch.size() <= batchSize);
				count[0] += batch.size();
			}));
		}
		assertEquals(301000L, count[0]);
	}
}
