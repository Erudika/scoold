/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 * Licensed under the Apache License, Version 2.0.
 */
package com.erudika.scoold.controllers;

import com.erudika.para.client.ParaClient;
import com.erudika.para.core.Sysprop;
import com.erudika.para.core.utils.Para;
import com.erudika.scoold.core.Profile;
import com.erudika.scoold.api.ApiController;
import com.erudika.scoold.utils.ScooldUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Test;
import org.junit.Before;
import org.junit.After;
import java.util.concurrent.CompletableFuture;
import static org.junit.Assert.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.boot.servlet.autoconfigure.MultipartProperties;
import org.springframework.util.unit.DataSize;
import static org.mockito.Mockito.*;

public class ImportSecurityTest {
	private ParaClient pc;
	private ScooldUtils utils;
	private HttpServletRequest req;
	private HttpServletResponse res;
	private AdminController controller;
	private MultipartProperties multipart;
	private String previousExecutor;

	@Before
	public void setUp() {
		previousExecutor = System.getProperty("para.executor_service_enabled");
		System.setProperty("para.executor_service_enabled", "true");
		pc = mock(ParaClient.class);
		utils = mock(ScooldUtils.class);
		req = mock(HttpServletRequest.class);
		res = mock(HttpServletResponse.class);
		Profile admin = new Profile();
		admin.setId("profile:admin");
		when(utils.getAuthUser(req)).thenReturn(admin);
		when(utils.isAdmin(admin)).thenReturn(true);
		when(utils.getParaClient()).thenReturn(pc);
		when(pc.create(any(Sysprop.class))).thenAnswer(call -> call.getArgument(0));
		when(pc.createAllAsync(anyList())).thenAnswer(call ->
				CompletableFuture.completedFuture(new java.util.ArrayList<>(call.getArgument(0))));
		when(pc.updateAsync(any(Sysprop.class))).thenAnswer(call ->
				CompletableFuture.completedFuture(call.getArgument(0)));
		when(pc.invokePatchAsync(anyString(), any(), eq(java.util.Map.class)))
				.thenReturn(CompletableFuture.completedFuture(java.util.Map.of()));
		multipart = new MultipartProperties();
		controller = new AdminController(utils, null, multipart);
	}

	@After
	public void tearDown() {
		if (previousExecutor == null) {
			System.clearProperty("para.executor_service_enabled");
		} else {
			System.setProperty("para.executor_service_enabled", previousExecutor);
		}
	}

	@Test
	public void rejectsOversizedSourcesInBothImportFormats() throws Exception {
		multipart.setMaxFileSize(DataSize.ofBytes(16));
		for (boolean stackOverflow : new boolean[]{false, true}) {
			clearInvocations(res);
			restore("posts.json", "[" + " ".repeat(128) + "]", stackOverflow, 413);
		}
	}

	@Test
	public void rejectsIncompleteZipBeforeDeleteAll() throws Exception {
		byte[] full = zip("backup.json", "[]");
		assertNull(run(java.util.Arrays.copyOf(full, full.length - 22), "backup.zip", false, true, false));
		verify(res).setStatus(400);
		verify(pc, never()).deleteAll(anyList());
		verify(pc, never()).readEverything(any());
	}

	@Test
	public void limitsStandaloneJsonAndTheApiWrapper() throws Exception {
		multipart.setMaxFileSize(DataSize.ofBytes(16));
		run(("[" + " ".repeat(128) + "]").getBytes(StandardCharsets.UTF_8), "backup.json", false, false, true);
		verify(res).setStatus(413);
		verify(pc, never()).createAllAsync(anyList());
	}

	@Test
	public void importsValidBackupsUsingAsyncClientThroughBothEntryPoints() throws Exception {
		String json = "[{\"id\":\"one\",\"type\":\"sysprop\"}]";
		assertNotNull(run(zip("backup.json", json), "backup.zip", false, false, false));
		run(json.getBytes(StandardCharsets.UTF_8), "backup.json", false, false, true);
		verify(pc, times(2)).createAllAsync(argThat(batch -> batch.size() == 1 && batch.get(0).getId().equals("one")));
		verify(pc, never()).createAll(anyList());
		verify(pc, atLeastOnce()).updateAsync(any(Sysprop.class));
		verify(pc, never()).update(any());
		verify(res, never()).setStatus(anyInt());
	}

	@Test
	public void importsStackOverflowTags() throws Exception {
		assertNotNull(run(zip("tags.json", "[{\"name\":\"java\",\"count\":1}]"), "backup.zip", true, false, false));
		verify(pc).createAllAsync(argThat(batch -> batch.size() == 1 && batch.get(0).getType().equals("tag")));
	}

	@Test
	public void limitsSourcesContainingBinaryEntries() throws Exception {
		multipart.setMaxFileSize(DataSize.ofBytes(2));
		assertNull(run(zip("uploads/image.png", "abc"), "backup.zip", false, false, false));
		verify(res).setStatus(413);
	}

	@Test
	public void reportsDatabaseFailuresInsteadOfSuccess() throws Exception {
		when(pc.createAllAsync(anyList())).thenReturn(CompletableFuture.completedFuture(null));
		assertNull(run(zip("backup.json", "[{\"id\":\"one\",\"type\":\"sysprop\"}]"), "backup.zip", false, false, false));
		verify(res).setStatus(500);
	}

	@Test
	public void acceptsHybridNullAcknowledgmentsAndUsesAsyncPatches() throws Exception {
		System.setProperty("para.executor_service_enabled", "false");
		assertFalse(Para.getConfig().executorServiceEnabled());
		when(pc.createAllAsync(anyList())).thenReturn(CompletableFuture.completedFuture(null));
		when(pc.updateAsync(any(Sysprop.class))).thenReturn(CompletableFuture.completedFuture(null));
		when(pc.invokePatchAsync(anyString(), any(), eq(java.util.Map.class)))
				.thenReturn(CompletableFuture.completedFuture(null));
		String comment = "[{\"id\":1,\"text\":\"test\",\"postId\":2,\"userId\":3,\"creationDate\":\"2026-01-01T00:00:00Z\"}]";
		assertNotNull(run(zip("comments.json", comment), "backup.zip", true, false, false));
		verify(pc).createAllAsync(anyList());
		verify(pc).invokePatchAsync(eq("_batch"), anyList(), eq(java.util.Map.class));
		verify(pc, atLeastOnce()).updateAsync(any(Sysprop.class));
		verify(pc, never()).createAll(anyList());
		verify(pc, never()).invokePatch(anyString(), any(), any());
		verify(pc, never()).update(any());
		verify(res, never()).setStatus(anyInt());
		when(pc.createAllAsync(anyList())).thenReturn(CompletableFuture.completedFuture(java.util.List.of()));
		assertNotNull(run(zip("backup.json", "[{\"id\":\"one\",\"type\":\"sysprop\"}]"),
				"backup.zip", false, false, false));
	}

	@Test
	public void reportsExceptionalAsyncBatchFailures() throws Exception {
		CompletableFuture<java.util.List<com.erudika.para.core.ParaObject>> failed = new CompletableFuture<>();
		failed.completeExceptionally(new IllegalStateException("private database detail"));
		when(pc.createAllAsync(anyList())).thenReturn(failed);
		assertNull(run(zip("backup.json", "[{\"id\":\"one\",\"type\":\"sysprop\"}]"), "backup.zip", false, false, false));
		verify(res).setStatus(500);
	}

	@Test
	public void waitsForTheCurrentAsyncBatchBeforeSubmittingAnother() throws Exception {
		String previousBatchSize = System.getProperty("scoold.import_batch_size");
		System.setProperty("scoold.import_batch_size", "1");
		var entered = new java.util.concurrent.CountDownLatch(1);
		var finished = new java.util.concurrent.CountDownLatch(1);
		var submitted = new java.util.concurrent.atomic.AtomicReference<java.util.List<com.erudika.para.core.ParaObject>>();
		var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
		var result = new java.util.concurrent.atomic.AtomicReference<String>();
		CompletableFuture<java.util.List<com.erudika.para.core.ParaObject>> pending = new CompletableFuture<>();
		when(pc.createAllAsync(anyList())).thenAnswer(call -> {
			java.util.List<com.erudika.para.core.ParaObject> batch = new java.util.ArrayList<>(call.getArgument(0));
			if (submitted.compareAndSet(null, batch)) {
				entered.countDown();
				return pending;
			}
			return CompletableFuture.completedFuture(batch);
		});
		byte[] body = zip("backup.json", "[{\"id\":\"one\",\"type\":\"sysprop\"},{\"id\":\"two\",\"type\":\"sysprop\"}]");
		Thread worker = new Thread(() -> {
			try {
				result.set(run(body, "backup.zip", false, false, false));
			} catch (Throwable e) {
				failure.set(e);
			} finally {
				finished.countDown();
			}
		});
		try {
			worker.start();
			assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
			assertFalse(finished.await(100, java.util.concurrent.TimeUnit.MILLISECONDS));
			verify(pc, times(1)).createAllAsync(anyList());
			pending.complete(submitted.get());
			assertTrue(finished.await(5, java.util.concurrent.TimeUnit.SECONDS));
			assertNull(failure.get());
			assertNotNull(result.get());
			verify(pc, times(2)).createAllAsync(anyList());
		} finally {
			pending.complete(java.util.List.of());
			worker.join(5000);
			if (previousBatchSize == null) {
				System.clearProperty("scoold.import_batch_size");
			} else {
				System.setProperty("scoold.import_batch_size", previousBatchSize);
			}
		}
	}

	@Test
	public void rejectsNonAdministratorsBeforeOpeningSources() throws Exception {
		when(utils.isAdmin(any())).thenReturn(false);
		assertNull(run(zip("backup.json", "[]"), "backup.zip", false, false, false));
		verify(res).setStatus(403);
		verify(pc, never()).create(any());
	}

	private void restore(String entry, String json, boolean stackOverflow, int status) throws Exception {
		run(zip(entry, json), "backup.zip", stackOverflow, false, false);
		verify(res).setStatus(status);
		verify(pc, never()).createAll(anyList());
		verify(pc, never()).createAllAsync(anyList());
	}

	private byte[] zip(String entry, String content) throws Exception {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			zip.putNextEntry(new ZipEntry(entry));
			zip.write(content.getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
		}
		return bytes.toByteArray();
	}

	private String run(byte[] bytes, String name, boolean isso, boolean deleteAll, boolean api) throws Exception {
		MultipartFile file = mock(MultipartFile.class);
		when(file.isEmpty()).thenReturn(false);
		when(file.getOriginalFilename()).thenReturn(name);
		when(file.getInputStream()).thenReturn(new ByteArrayInputStream(bytes));
		if (api) {
			new ApiController(utils, pc, null, null, null, null, null, null, null, null, null,
					controller, null).restore(file, isso, deleteAll, req, res);
			return null;
		}
		return controller.restore(file, isso, deleteAll, req, res);
	}
}
