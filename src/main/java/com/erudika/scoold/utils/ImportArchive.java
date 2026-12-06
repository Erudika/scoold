/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */
package com.erudika.scoold.utils;

import com.erudika.para.core.utils.ParaObjectUtils;
import com.erudika.scoold.ScooldConfig;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.util.TokenBuffer;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.springframework.boot.servlet.autoconfigure.MultipartProperties;

/**
 * One bounded import. Temporary names never come from archive entries.
 * The staging location must protect temporary directories from untrusted local processes.
 */
public final class ImportArchive implements AutoCloseable {
	private static final Semaphore CAPACITY = new Semaphore(1);
	private final java.util.function.LongSupplier clock;
	private final long start;
	private final long compressed, entryLimit, totalLimit, maxZipEntries, maxJsonObjects, objectLimit, batchLimit, duration;
	private final int batchSize;
	private final long mappingEntries, mappingBytes;
	private final Path directory;
	private final Path body;
	private ZipFile zip;
	private long total, jsonObjects;

	/** Creates and validates a staged source before any destructive import operation. */
	public ImportArchive(InputStream input, boolean zipped, ScooldConfig conf, MultipartProperties multipart)
			throws IOException {
		this(input, zipped, conf.importBatchSize(), Limits.from(multipart), System::nanoTime);
	}

	ImportArchive(InputStream input, boolean zipped, int batchSize, Limits limits, java.util.function.LongSupplier clock)
			throws IOException {
		this.clock = clock;
		start = clock.getAsLong();
		compressed = limits.maxSourceBytes();
		entryLimit = limits.maxExpandedEntryBytes();
		totalLimit = limits.maxExpandedTotalBytes();
		maxZipEntries = limits.maxZipEntries();
		maxJsonObjects = limits.maxJsonObjects();
		objectLimit = limits.maxObjectBytes();
		batchLimit = limits.maxBatchBytes();
		duration = TimeUnit.SECONDS.toNanos(limits.maxDurationSeconds());
		mappingEntries = limits.maxMappingEntries();
		mappingBytes = limits.maxMappingBytes();
		this.batchSize = batchSize;
		if (batchSize < 1 || batchSize > 1000) {
			throw new IllegalArgumentException("Invalid import batch size.");
		}
		if (!CAPACITY.tryAcquire()) {
			throw new Rejected(429);
		}
		Path temp = null;
		try {
			Path base = limits.stagingBase().toAbsolutePath().normalize();
			Files.createDirectories(base);
			if (Files.isSymbolicLink(base)) {
				throw new IOException("Import staging base is a symbolic link.");
			}
			temp = Files.createTempDirectory(base.toRealPath(), "scoold-import-");
			directory = temp;
			body = directory.resolve("body");
			try (OutputStream out = Files.newOutputStream(body)) {
				copy(input, out, compressed);
			}
			if (zipped) {
				ZipDirectory.validate(body, maxZipEntries, limits.maxCentralBytes(), this);
				zip = new ZipFile(body.toFile());
				if (zip.size() == 0) {
					throw new IOException("Empty import archive.");
				}
				if (zip.size() > maxZipEntries) {
					throw new Rejected(413);
				}
			}
		} catch (IOException | RuntimeException | Error e) {
			try {
				if (zip != null) {
					zip.close();
				}
				if (temp != null) {
					Files.deleteIfExists(temp.resolve("body"));
					Files.delete(temp);
				}
			} catch (IOException cleanup) {
				e.addSuppressed(cleanup);
			} finally {
				CAPACITY.release();
			}
			throw e;
		}
	}

	/**
	 * Internal safety policy, not application configuration. Tests can use small budgets.
	 * ZIP entries count files/directories; JSON objects count records across those files.
	 */
	record Limits(long maxSourceBytes, long maxExpandedEntryBytes, long maxExpandedTotalBytes,
			long maxZipEntries, long maxJsonObjects, long maxObjectBytes, long maxBatchBytes,
			long maxDurationSeconds, long maxMappingEntries, long maxMappingBytes, long maxCentralBytes,
			Path stagingBase) {
		Limits {
			if (maxSourceBytes < 0 || maxExpandedEntryBytes <= 0 || maxExpandedTotalBytes <= 0
					|| maxZipEntries <= 0 || maxJsonObjects <= 0 || maxObjectBytes <= 0
					|| maxObjectBytes > Integer.MAX_VALUE || maxBatchBytes <= 0 || maxDurationSeconds <= 0
					|| maxMappingEntries <= 0 || maxMappingBytes <= 0 || maxCentralBytes <= 0) {
				throw new IllegalArgumentException("Invalid import limit.");
			}
			java.util.Objects.requireNonNull(stagingBase);
		}

		static Limits from(MultipartProperties multipart) {
			long fileBytes = multipart.getMaxFileSize().toBytes();
			long requestBytes = multipart.getMaxRequestSize().toBytes();
			long sourceBytes;
			if (fileBytes < 0 && requestBytes < 0) {
				// Unlimited multipart settings must not make import staging unbounded.
				sourceBytes = 1536L << 20;
			} else if (fileBytes < 0) {
				sourceBytes = requestBytes;
			} else if (requestBytes < 0) {
				sourceBytes = fileBytes;
			} else {
				sourceBytes = Math.min(fileBytes, requestBytes);
			}
			String location = multipart.getLocation();
			Path base = location == null || location.isBlank()
					? Path.of(System.getProperty("java.io.tmpdir")) : Path.of(location);
			return new Limits(sourceBytes, 8L << 30, 8L << 30, 100000, 20000000, 1L << 20,
					16L << 20, 3600, 100000, 16L << 20, 64L << 20, base);
		}
	}

	/** Checks a cooperative deadline; blocked I/O is not interrupted. */
	public void check() throws IOException {
		if (clock.getAsLong() - start >= duration) {
			throw new Rejected(408);
		}
	}

	/** Processes every entry, including data which the caller chooses to ignore. */
	public void read(String filename, EntryConsumer consumer) throws Exception {
		if (zip == null) {
			try (InputStream input = bounded(Files.newInputStream(body))) {
				consumer.accept(filename, input);
				input.transferTo(OutputStream.nullOutputStream());
			}
			return;
		}
		var entries = zip.entries();
		while (entries.hasMoreElements()) {
			check();
			ZipEntry entry = entries.nextElement();
			try (InputStream input = bounded(zip.getInputStream(entry))) {
				CRC32 crc = new CRC32();
				InputStream checked = new java.util.zip.CheckedInputStream(input, crc);
				consumer.accept(entry.getName(), checked);
				checked.transferTo(OutputStream.nullOutputStream());
				if (crc.getValue() != entry.getCrc()) {
					throw new IOException("Invalid entry checksum.");
				}
			}
		}
	}

	/** Streams JSON arrays in batches limited by input bytes, tokens, and object count. */
	public void json(InputStream input, BatchConsumer consumer) throws Exception {
		JsonFactory factory = ParaObjectUtils.getJsonMapper().getFactory().copy();
		factory.setStreamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(128)
				.maxStringLength((int) objectLimit).maxNameLength((int) objectLimit).build());
		// The entry owner must still drain and verify the checksum after parsing.
		factory.disable(JsonParser.Feature.AUTO_CLOSE_SOURCE);
		try (JsonParser parser = factory.createParser(input)) {
			if (parser.nextToken() != JsonToken.START_ARRAY) {
				throw new IOException("Expected an import array.");
			}
			List<Map<String, Object>> batch = new ArrayList<>();
			long bytes = 0, tokens = 0;
			while (parser.nextToken() != JsonToken.END_ARRAY) {
				check();
				if (parser.currentToken() != JsonToken.START_OBJECT) {
					throw new IOException("Expected an import object.");
				}
				if (++jsonObjects > maxJsonObjects) {
					throw new Rejected(413);
				}
				long begin = parser.currentTokenLocation().getByteOffset();
				if (begin < 0) {
					throw new IOException("Import JSON must use UTF-8.");
				}
				int depth = 0, objectTokens = 0;
				long objectBytes;
				Map<String, Object> object;
				try (TokenBuffer buffer = new TokenBuffer(parser)) {
					do {
						check();
						JsonToken token = parser.currentToken();
						if (token == null) {
							throw new IOException("Incomplete import object.");
						}
						if (++objectTokens > 16384) {
							throw new Rejected(413);
						}
						if (token.isStructStart()) {
							depth++;
						} else if (token.isStructEnd()) {
							depth--;
						}
						buffer.copyCurrentEvent(parser);
						objectBytes = parser.currentLocation().getByteOffset() - begin;
						if (objectBytes < 0 || objectBytes > Math.min(objectLimit, batchLimit)) {
							throw new Rejected(413);
						}
						if (depth > 0) {
							parser.nextToken();
						}
					} while (depth > 0);
					try (JsonParser buffered = buffer.asParserOnFirstToken()) {
						object = ParaObjectUtils.getJsonMapper().readValue(buffered,
								new TypeReference<Map<String, Object>>() { });
					}
				}
				if (!batch.isEmpty() && (bytes > batchLimit - objectBytes || tokens + objectTokens > 65536)) {
					check();
					consumer.accept(batch);
					batch.clear();
					bytes = 0;
					tokens = 0;
				}
				batch.add(object);
				bytes += objectBytes;
				tokens += objectTokens;
				if (batch.size() >= batchSize) {
					check();
					consumer.accept(batch);
					batch.clear();
					bytes = 0;
					tokens = 0;
				}
			}
			if (parser.nextToken() != null) {
				throw new IOException("Unexpected trailing import data.");
			}
			if (!batch.isEmpty()) {
				check();
				consumer.accept(batch);
			}
		}
	}

	private InputStream bounded(InputStream input) {
		return new FilterInputStream(input) {
			private long bytes;
			@Override
			public int read() throws IOException {
				byte[] b = new byte[1];
				return read(b, 0, 1) == -1 ? -1 : b[0] & 255;
			}
			@Override
			public int read(byte[] b, int off, int len) throws IOException {
				check();
				if (len == 0) {
					return 0;
				}
				long remaining = Math.min(entryLimit - bytes, totalLimit - total);
				int n = in.read(b, off, (int) Math.min(len, remaining < len ? remaining + 1 : len));
				check();
				if (n > remaining) {
					throw new Rejected(413);
				}
				if (n > 0) {
					bytes += n;
					total += n;
				}
				return n;
			}
			@Override
			public long skip(long n) throws IOException {
				return n <= 0 ? 0 : Math.max(0, read(new byte[(int) Math.min(n, 8192)]));
			}
		};
	}

	/** Restores one file without retaining its entire contents in memory. */
	public void binary(InputStream input, BinaryConsumer consumer) throws Exception {
		Path file = directory.resolve("binary");
		try {
			try (OutputStream output = Files.newOutputStream(file)) {
				copy(input, output, entryLimit);
			}
			check();
			try (InputStream staged = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
				consumer.accept(staged, Files.size(file));
			}
			check();
		} finally {
			Files.deleteIfExists(file);
		}
	}

	private void copy(InputStream input, OutputStream output, long limit) throws IOException {
		byte[] buffer = new byte[8192];
		long count = 0;
		while (true) {
			check();
			int n = input.read(buffer, 0, (int) Math.min(buffer.length,
					limit - count < buffer.length ? limit - count + 1 : buffer.length));
			check();
			if (n == -1) {
				return;
			}
			if (n == 0) {
				throw new IOException("Unable to read import.");
			}
			if (n > limit - count) {
				throw new Rejected(413);
			}
			output.write(buffer, 0, n);
			count += n;
		}
	}

	/** Bounded retained state for Stack Overflow's cross-entry references. */
	public <V> Map<String, V> mapping() {
		return new LinkedHashMap<>() {
			private static final long serialVersionUID = 1L;
			private final Map<String, Integer> sizes = new LinkedHashMap<>();
			private long bytes;
			@Override
			public V put(String key, V value) {
				try {
					check();
					int size = ParaObjectUtils.getJsonMapper().writeValueAsBytes(Map.of(key, value)).length;
					long next = bytes - sizes.getOrDefault(key, 0) + size;
					if ((!containsKey(key) && size() >= mappingEntries) || next > mappingBytes) {
						throw new Rejected(413);
					}
					sizes.put(key, size);
					bytes = next;
					return super.put(key, value);
				} catch (IOException e) {
					throw new java.io.UncheckedIOException(e);
				}
			}
		};
	}

	@Override
	public void close() throws IOException {
		try {
			if (zip != null) {
				zip.close();
			}
		} finally {
			try {
				Files.deleteIfExists(body);
				Files.delete(directory);
			} finally {
				CAPACITY.release();
			}
		}
	}

	@FunctionalInterface
	public interface EntryConsumer {
		void accept(String name, InputStream input) throws Exception;
	}
	@FunctionalInterface
	public interface BatchConsumer {
		void accept(List<Map<String, Object>> objects) throws Exception;
	}
	@FunctionalInterface
	public interface BinaryConsumer {
		void accept(InputStream input, long size) throws Exception;
	}
	public static final class Rejected extends IOException {
		private static final long serialVersionUID = 1L;
		private final int status;
		public Rejected(int status) {
			super("Import exceeds configured limits or capacity.");
			this.status = status;
		}
		public int getStatus() {
			return status;
		}
	}
}
