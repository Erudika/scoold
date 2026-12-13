/*
 * Copyright 2013-2026 Erudika. https://erudika.com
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
 *
 * For issues and patches go to: https://github.com/erudika
 */
package com.erudika.scoold.controllers;

import com.erudika.para.client.ParaClient;
import com.erudika.para.core.Sysprop;
import com.erudika.para.core.utils.Pager;
import com.erudika.scoold.ScooldConfig;
import com.erudika.scoold.core.Profile;
import com.erudika.scoold.utils.ScooldUtils;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipInputStream;
import static org.junit.Assert.*;
import org.junit.Test;
import org.mockito.MockedStatic;
import static org.mockito.Mockito.*;
import org.springframework.boot.servlet.autoconfigure.MultipartProperties;

public class ExportPerformanceTest {
	@Test
	public void exportDoesNotFetchRelatedUserWhenWritingProfile() throws Exception {
		ParaClient pc = mock(ParaClient.class);
		ScooldUtils utils = mock(ScooldUtils.class);
		HttpServletRequest req = mock(HttpServletRequest.class);
		HttpServletResponse res = mock(HttpServletResponse.class);
		Profile admin = new Profile();
		admin.setId("profile:admin");
		Profile profile = spy(new Profile());
		profile.setId("profile:test");
		profile.setPersonalApiToken("test-token");
		profile.addProperty("custom", List.of("value"));
		doReturn(null).when(profile).getUser();
		when(utils.getAuthUser(req)).thenReturn(admin);
		when(utils.isAdmin(admin)).thenReturn(true);
		when(utils.getParaClient()).thenReturn(pc);
		when(pc.findQuery(eq(""), eq("*"), any(Pager.class))).thenReturn(List.of(profile), Collections.emptyList());
		AdminController controller = new AdminController(utils, null, new MultipartProperties());
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		when(res.getOutputStream()).thenReturn(servletStream(out));
		try (MockedStatic<ScooldUtils> statics = mockStatic(ScooldUtils.class, CALLS_REAL_METHODS)) {
			statics.when(ScooldUtils::getInstance).thenReturn(utils);
			controller.backup(req, res).getBody().writeTo(out);
			verify(profile, never()).getUser();
		}
		try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(out.toByteArray()))) {
			assertNotNull(zip.getNextEntry());
			String json = new String(zip.readAllBytes(), StandardCharsets.UTF_8);
			assertTrue(json.contains("profile:test"));
			assertTrue(json.contains("\"personalApiToken\":\"test-token\""));
			assertTrue(json.contains("\"custom\":[\"value\"]"));
		}
	}

	@Test
	public void directExportUsesConfiguredPageSizeAndPreservesAllPages() throws Exception {
		String previous = System.getProperty("scoold.export_page_size");
		try {
			for (int pageSize : new int[]{30, 100, 500}) {
				System.setProperty("scoold.export_page_size", Integer.toString(pageSize));
				ParaClient pc = mock(ParaClient.class);
				ScooldUtils utils = mock(ScooldUtils.class);
				HttpServletRequest req = mock(HttpServletRequest.class);
				HttpServletResponse res = mock(HttpServletResponse.class);
				Profile admin = new Profile();
				admin.setId("profile:admin");
				when(utils.getAuthUser(req)).thenReturn(admin);
				when(utils.isAdmin(admin)).thenReturn(true);
				when(utils.getParaClient()).thenReturn(pc);
				AtomicInteger calls = new AtomicInteger();
				when(pc.findQuery(eq(""), eq("*"), any(Pager.class))).thenAnswer(call -> {
					Pager pager = call.getArgument(2);
					assertEquals(pageSize, pager.getLimit());
					int page = calls.getAndIncrement();
					if (page == 0) {
						pager.setLastKey("next");
						return List.of(new Sysprop("test"));
					}
					assertEquals("next", pager.getLastKey());
					return page == 1 ? List.of(new Sysprop("second")) : Collections.emptyList();
				});
				AdminController controller = new AdminController(utils, null, new MultipartProperties());
				ByteArrayOutputStream out = new ByteArrayOutputStream();
				when(res.getOutputStream()).thenReturn(servletStream(out));
				controller.backup(req, res).getBody().writeTo(out);
				assertEquals(3, calls.get());
				try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(out.toByteArray()))) {
					assertNotNull(zip.getNextEntry());
					assertTrue(new String(zip.readAllBytes(), StandardCharsets.UTF_8).contains("test"));
					assertNotNull(zip.getNextEntry());
					assertTrue(new String(zip.readAllBytes(), StandardCharsets.UTF_8).contains("second"));
					assertNotNull(zip.getNextEntry());
					assertEquals("[]", new String(zip.readAllBytes(), StandardCharsets.UTF_8));
					assertNull(zip.getNextEntry());
				}
			}
		} finally {
			if (previous == null) {
				System.clearProperty("scoold.export_page_size");
			} else {
				System.setProperty("scoold.export_page_size", previous);
			}
		}
	}

	@Test
	public void exportPageSizeIsBounded() {
		String previous = System.getProperty("scoold.export_page_size");
		try {
			ScooldConfig config = new ScooldConfig();
			System.setProperty("scoold.export_page_size", "0");
			assertEquals(1, config.exportPageSize());
			System.setProperty("scoold.export_page_size", "2001");
			assertEquals(2000, config.exportPageSize());
		} finally {
			if (previous == null) {
				System.clearProperty("scoold.export_page_size");
			} else {
				System.setProperty("scoold.export_page_size", previous);
			}
		}
	}

	private ServletOutputStream servletStream(ByteArrayOutputStream out) {
		return new ServletOutputStream() {
			@Override
			public void write(int value) {
				out.write(value);
			}

			@Override
			public boolean isReady() {
				return true;
			}

			@Override
			public void setWriteListener(WriteListener listener) {
			}
		};
	}
}
