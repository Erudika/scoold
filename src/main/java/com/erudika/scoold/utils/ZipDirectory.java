/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 * Licensed under the Apache License, Version 2.0.
 */
package com.erudika.scoold.utils;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;

/** Bounds central-directory allocation before opening a ZipFile, including ZIP64. */
final class ZipDirectory {
	private ZipDirectory() { }

	static void validate(Path file, long maxEntries, long maxBytes, ImportArchive archive) throws IOException {
		archive.check();
		try (SeekableByteChannel channel = Files.newByteChannel(file)) {
			long size = channel.size();
			int length = (int) Math.min(size, 65557);
			if (length < 22) {
				throw invalid();
			}
			ByteBuffer tail = read(channel, size - length, length);
			int footer = -1;
			for (int i = length - 22; i >= 0; i--) {
				if (u32(tail, i) == 0x06054b50L && i + 22 + u16(tail, i + 20) == length) {
					footer = i;
					break;
				}
			}
			if (footer < 0 || u16(tail, footer + 4) != 0 || u16(tail, footer + 6) != 0
					|| u16(tail, footer + 8) != u16(tail, footer + 10)) {
				throw invalid();
			}
			Directory directory = directory(channel, tail, footer, size - length + footer);
			long count = directory.count, bytes = directory.bytes, offset = directory.offset, end = directory.end;
			if (count < 0 || bytes < 0 || offset < 0 || offset > end || bytes != end - offset) {
				throw invalid();
			}
			if (count > maxEntries || bytes > maxBytes) {
				throw new ImportArchive.Rejected(413);
			}
			validateRecords(channel, directory, maxEntries, archive);
		}
	}

	private static Directory directory(SeekableByteChannel channel, ByteBuffer tail, int footer, long end)
			throws IOException {
		long count = u16(tail, footer + 10), bytes = u32(tail, footer + 12), offset = u32(tail, footer + 16);
		if (end >= 20 && u32(read(channel, end - 20, 20), 0) == 0x07064b50L) {
			Directory extended = zip64(channel, read(channel, end - 20, 20), end);
			if ((count != 65535 && count != extended.count) || (bytes != 0xffffffffL && bytes != extended.bytes)
					|| (offset != 0xffffffffL && offset != extended.offset)) {
				throw invalid();
			}
			return extended;
		}
		if (count == 65535 || bytes == 0xffffffffL || offset == 0xffffffffL) {
			throw invalid();
		}
		return new Directory(count, bytes, offset, end);
	}

	private static Directory zip64(SeekableByteChannel channel, ByteBuffer locator, long end) throws IOException {
		long position = locator.getLong(8);
		if (u32(locator, 4) != 0 || u32(locator, 16) != 1 || position < 0 || position > end - 76) {
			throw invalid();
		}
		ByteBuffer extended = read(channel, position, 56);
		long recordSize = extended.getLong(4);
		if (u32(extended, 0) != 0x06064b50L || recordSize < 44 || recordSize != end - 20 - position - 12
				|| u32(extended, 16) != 0 || u32(extended, 20) != 0
				|| extended.getLong(24) != extended.getLong(32)) {
			throw invalid();
		}
		return new Directory(extended.getLong(32), extended.getLong(40), extended.getLong(48), position);
	}

	private static void validateRecords(SeekableByteChannel channel, Directory directory, long maxEntries,
			ImportArchive archive) throws IOException {
		long offset = directory.offset, end = directory.end, actual = 0;
		while (offset < end) {
			archive.check();
			if (end - offset < 46) {
				throw invalid();
			}
			ByteBuffer header = read(channel, offset, 46);
			if (u32(header, 0) != 0x02014b50L || (u16(header, 8) & 1) != 0
					|| (u16(header, 10) != 0 && u16(header, 10) != 8) || u16(header, 34) != 0) {
				throw invalid();
			}
			offset += 46L + u16(header, 28) + u16(header, 30) + u16(header, 32);
			if (++actual > maxEntries) {
				throw new ImportArchive.Rejected(413);
			}
		}
		if (offset != end || actual != directory.count) {
			throw invalid();
		}
	}

	private record Directory(long count, long bytes, long offset, long end) { }

	private static ByteBuffer read(SeekableByteChannel channel, long position, int length) throws IOException {
		if (position < 0 || position > channel.size() || length > channel.size() - position) {
			throw invalid();
		}
		ByteBuffer buffer = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
		channel.position(position);
		while (buffer.hasRemaining()) {
			if (channel.read(buffer) <= 0) {
				throw invalid();
			}
		}
		buffer.flip();
		return buffer;
	}
	private static int u16(ByteBuffer buffer, int offset) {
		return Short.toUnsignedInt(buffer.getShort(offset));
	}
	private static long u32(ByteBuffer buffer, int offset) {
		return Integer.toUnsignedLong(buffer.getInt(offset));
	}
	private static IOException invalid() {
		return new IOException("Invalid ZIP directory.");
	}
}
