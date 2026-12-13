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
import com.erudika.para.core.App;
import com.erudika.para.core.ParaObject;
import com.erudika.para.core.Sysprop;
import com.erudika.para.core.Tag;
import com.erudika.para.core.User;
import com.erudika.para.core.Webhook;
import com.erudika.para.core.utils.Config;
import com.erudika.para.core.utils.Pager;
import com.erudika.para.core.utils.Para;
import com.erudika.para.core.utils.ParaObjectUtils;
import com.erudika.para.core.utils.Utils;
import com.erudika.scoold.ScooldConfig;
import static com.erudika.scoold.ScooldServer.ADMINLINK;
import static com.erudika.scoold.ScooldServer.HOMEPAGE;
import static com.erudika.scoold.ScooldServer.SIGNINLINK;
import com.erudika.scoold.core.Comment;
import com.erudika.scoold.core.Post;
import com.erudika.scoold.core.Profile;
import com.erudika.scoold.core.Question;
import com.erudika.scoold.core.Reply;
import com.erudika.scoold.utils.DashboardService;
import com.erudika.scoold.utils.ScooldUtils;
import com.erudika.scoold.utils.ImportArchive;
import org.springframework.boot.servlet.autoconfigure.MultipartProperties;
import static com.erudika.scoold.utils.ScooldUtils.MAX_SPACES;
import com.erudika.scoold.utils.Version;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.commons.lang3.time.DateUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 *
 * @author Alex Bogdanovski [alex@erudika.com]
 */
@Controller
@RequestMapping("/admin")
public class AdminController {

	private static final Logger logger = LoggerFactory.getLogger(AdminController.class);
	private static final ScooldConfig CONF = ScooldUtils.getConfig();
	private final String soDateFormat1 = "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'";
	private final String soDateFormat2 = "yyyy-MM-dd'T'HH:mm:ss'Z'";
	private final ScooldUtils utils;
	private final ParaClient pc;
	private final DashboardService dashboardService;
	private final MultipartProperties multipart;
	private final Pattern uploadsRegex;
	private final Pattern stackoverflowLinksRegex;
	private final Pattern refImageLinkRegex;

	public AdminController(ScooldUtils utils, DashboardService dashboardService, MultipartProperties multipart) {
		this.utils = utils;
		this.dashboardService = dashboardService;
		this.multipart = multipart;
		this.pc = utils.getParaClient();
		this.uploadsRegex = Pattern.compile("(http.*?)\\/upload\\/files\\/", Pattern.MULTILINE);
		this.stackoverflowLinksRegex = Pattern.compile("https:\\/\\/(stackoverflow|stackoverflowteams)\\.com"
				+ "\\/.*?\\/images\\/.*?\\/([^\\)\\s]+)", Pattern.MULTILINE);
		this.refImageLinkRegex = Pattern.compile("(\\]\\[\\d+\\]\\])(\\[\\d+\\])", Pattern.MULTILINE);
	}

	@GetMapping({"", "/dashboard"})
	public String get(HttpServletRequest req, Model model) {
		if (utils.isAuthenticated(req) && !utils.isAdmin(utils.getAuthUser(req))) {
			return "redirect:" + HOMEPAGE;
		} else if (!utils.isAuthenticated(req)) {
			return "redirect:" + SIGNINLINK + "?returnto=" + ADMINLINK;
		}
		String section = utils.getLang(req).get("admin.dashboard");
		model.addAttribute("path", "admin.vm");
		model.addAttribute("section", section);
		model.addAttribute("title", utils.getLang(req).get("administration.title") + " - " + section);
		String period = DashboardService.normalizePeriod(req.getParameter("period"));
		Map<String, Object> dashboard = dashboardService.getDashboard(period);
		model.addAttribute("dashboard", dashboard);
		model.addAttribute("dashboardSummary", dashboard.get("summary"));
		model.addAttribute("dashboardPeriod", period);
		model.addAttribute("trackingEnabled", CONF.activityTrackingEnabled());
		model.addAttribute("includeChartJS", true);
		Pager itemcount = utils.getPager("page", Config._TIMESTAMP, req);
		itemcount.setLimit(20);
		model.addAttribute("activities", dashboardService.getAuditLog(itemcount));
		model.addAttribute("itemcount", itemcount);
		return "base";
	}

	@GetMapping("/dashboard/data")
	@ResponseBody
	public ResponseEntity<Map<String, Object>> dashboardData(HttpServletRequest req) {
		if (!utils.isAuthenticated(req) || !utils.isAdmin(utils.getAuthUser(req))) {
			return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
		}
		String period = DashboardService.normalizePeriod(req.getParameter("period"));
		return ResponseEntity.ok(dashboardService.getDashboard(period));
	}

	@GetMapping("/spaces")
	public String spaces(HttpServletRequest req, Model model) {
		if (utils.isAuthenticated(req) && !utils.isAdmin(utils.getAuthUser(req))) {
			return "redirect:" + HOMEPAGE;
		} else if (!utils.isAuthenticated(req)) {
			return "redirect:" + SIGNINLINK + "?returnto=" + ADMINLINK;
		}
		String section = utils.getLang(req).get("spaces.title");
		model.addAttribute("path", "admin.vm");
		model.addAttribute("section", section);
		model.addAttribute("title", utils.getLang(req).get("administration.title") + " - " + section);

		Pager itemcount = utils.getPager("page", Config._TIMESTAMP, req);
		itemcount.setLimit(40);
		model.addAttribute("spaces", getSpaces(itemcount));
		model.addAttribute("itemcount", itemcount);
		model.addAttribute("isDefaultSpacePublic", utils.isDefaultSpacePublic());
		return "base";
	}

	@GetMapping("/webhooks")
	public String webhooks(HttpServletRequest req, Model model) {
		if (utils.isAuthenticated(req) && !utils.isAdmin(utils.getAuthUser(req))) {
			return "redirect:" + HOMEPAGE;
		} else if (!utils.isAuthenticated(req)) {
			return "redirect:" + SIGNINLINK + "?returnto=" + ADMINLINK;
		}
		String section = "Webhooks";
		model.addAttribute("path", "admin.vm");
		model.addAttribute("section", section);
		model.addAttribute("title", utils.getLang(req).get("administration.title") + " - " + section);

		Pager itemcount1 = utils.getPager("page1", Config._TIMESTAMP, req);
		model.addAttribute("webhooks", pc.findQuery(Utils.type(Webhook.class), "*", itemcount1));
		model.addAttribute("itemcount1", itemcount1);

		model.addAttribute("coreScooldTypes", utils.getCoreScooldTypes());
		model.addAttribute("customHookEvents", utils.getCustomHookEvents());
		return "base";
	}

	@GetMapping("/backup-and-restore")
	public String backups(HttpServletRequest req, Model model) {
		if (utils.isAuthenticated(req) && !utils.isAdmin(utils.getAuthUser(req))) {
			return "redirect:" + HOMEPAGE;
		} else if (!utils.isAuthenticated(req)) {
			return "redirect:" + SIGNINLINK + "?returnto=" + ADMINLINK;
		}
		String section = utils.getLang(req).get("backups.title");
		model.addAttribute("path", "admin.vm");
		model.addAttribute("section", section);
		model.addAttribute("title", utils.getLang(req).get("administration.title") + " - " + section);

		model.addAttribute("scooldimports", pc.findQuery("scooldimport", "*", new Pager(1, Config._TIMESTAMP, true, 7)));

		String importedCount = req.getParameter("imported");
		if (importedCount != null) {
			if (req.getParameter("success") != null) {
				model.addAttribute("infoStripMsg", "Started a new data import task. ");
			} else {
				model.addAttribute("infoStripMsg", "Data import task failed! The archive was partially imported.");
			}
		}
		return "base";
	}

	@GetMapping("/themes")
	public String themes(HttpServletRequest req, Model model) {
		if (utils.isAuthenticated(req) && !utils.isAdmin(utils.getAuthUser(req))) {
			return "redirect:" + HOMEPAGE;
		} else if (!utils.isAuthenticated(req)) {
			return "redirect:" + SIGNINLINK + "?returnto=" + ADMINLINK;
		}
		String section = utils.getLang(req).get("admin.themes");
		model.addAttribute("path", "admin.vm");
		model.addAttribute("section", section);
		model.addAttribute("title", utils.getLang(req).get("administration.title") + " - " + section);

		Sysprop theme = utils.getCustomTheme();
		String themeCSS = (String) theme.getProperty("theme");
		model.addAttribute("selectedTheme", theme.getName());
		model.addAttribute("customTheme", StringUtils.isBlank(themeCSS) ? utils.getDefaultTheme() : themeCSS);
		return "base";
	}

	@GetMapping("/api-keys")
	public String apikeys(HttpServletRequest req, Model model) {
		if (utils.isAuthenticated(req) && !utils.isAdmin(utils.getAuthUser(req))) {
			return "redirect:" + HOMEPAGE;
		} else if (!utils.isAuthenticated(req)) {
			return "redirect:" + SIGNINLINK + "?returnto=" + ADMINLINK;
		}
		String section = utils.getLang(req).get("admin.apikeys");
		model.addAttribute("path", "admin.vm");
		model.addAttribute("section", section);
		model.addAttribute("title", utils.getLang(req).get("administration.title") + " - " + section);

		if (CONF.apiEnabled()) {
			model.addAttribute("apiKeys", utils.getApiKeys());
			model.addAttribute("apiKeysExpirations", utils.getApiKeysExpirations());
		}
		return "base";
	}

	@GetMapping("/configuration")
	public String config(HttpServletRequest req, Model model) {
		if (utils.isAuthenticated(req) && !utils.isAdmin(utils.getAuthUser(req))) {
			return "redirect:" + HOMEPAGE;
		} else if (!utils.isAuthenticated(req)) {
			return "redirect:" + SIGNINLINK + "?returnto=" + ADMINLINK;
		}
		String section = utils.getLang(req).get("admin.configuration");
		model.addAttribute("path", "admin.vm");
		model.addAttribute("section", section);
		model.addAttribute("title", utils.getLang(req).get("administration.title") + " - " + section);

		Map<String, Object> configMetadata = new LinkedHashMap<String, Object>();
		if (CONF.configEditingEnabled()) {
			try {
				configMetadata = ParaObjectUtils.getJsonReader(Map.class).
						readValue(CONF.renderConfigDocumentation("json", true));
			} catch (IOException ex) { }
		}

		model.addAttribute("configMap", CONF);
		model.addAttribute("configMetadata", configMetadata);
		return "base";
	}

	@GetMapping("/environment")
	public String environment(HttpServletRequest req, Model model) {
		if (utils.isAuthenticated(req) && !utils.isAdmin(utils.getAuthUser(req))) {
			return "redirect:" + HOMEPAGE;
		} else if (!utils.isAuthenticated(req)) {
			return "redirect:" + SIGNINLINK + "?returnto=" + ADMINLINK;
		}
		String section = utils.getLang(req).get("admin.environment");
		model.addAttribute("path", "admin.vm");
		model.addAttribute("section", section);
		model.addAttribute("title", utils.getLang(req).get("administration.title") + " - " + section);

		model.addAttribute("scooldVersion", Version.getVersion());
		model.addAttribute("scooldRevision", Version.getRevision());
		model.addAttribute("endpoint", CONF.redirectUri());
		model.addAttribute("paraapp", CONF.paraAccessKey());
		model.addAttribute("paraver", pc.getServerVersion());
		model.addAttribute("licenses", readLicenses());
		return "base";
	}

	@GetMapping("/system")
	public String system(HttpServletRequest req, Model model) {
		if (utils.isAuthenticated(req) && !utils.isAdmin(utils.getAuthUser(req))) {
			return "redirect:" + HOMEPAGE;
		} else if (!utils.isAuthenticated(req)) {
			return "redirect:" + SIGNINLINK + "?returnto=" + ADMINLINK;
		}
		String section = utils.getLang(req).get("admin.system");
		model.addAttribute("path", "admin.vm");
		model.addAttribute("section", section);
		model.addAttribute("title", utils.getLang(req).get("administration.title") + " - " + section);
		return "base";
	}

	@PostMapping("/add-space")
	public String addSpace(@RequestParam String space,
			@RequestParam(required = false, defaultValue = "false") Boolean assigntoall,
			HttpServletRequest req, HttpServletResponse res, Model model) {
		Profile authUser = utils.getAuthUser(req);
		if (!StringUtils.isBlank(space) && utils.isAdmin(authUser)) {
			Sysprop spaceObj = utils.buildSpaceObject(space);
			if (utils.isDefaultSpace(spaceObj.getId()) || pc.getCount("scooldspace") >= MAX_SPACES ||
					pc.read(spaceObj.getId()) != null) {
				model.addAttribute("error", Map.of("name", "Space exists or maximum number of spaces reached."));
			} else {
				if (assigntoall) {
					spaceObj.setTags(List.of("assign-to-all"));
					utils.assingSpaceToAllUsers(spaceObj);
				}
				if (pc.create(spaceObj) != null) {
					authUser.getSpaces().add(spaceObj.getId() + Para.getConfig().separator() + spaceObj.getName());
					authUser.update();
					model.addAttribute("space", spaceObj);
					utils.addSpaceToCachedList(spaceObj);
					utils.triggerHookEvent("space.create", spaceObj, req);
				} else {
					model.addAttribute("error", Collections.singletonMap("name", utils.getLang(req).get("posts.error1")));
				}
			}
		} else {
			model.addAttribute("error", Collections.singletonMap("name", utils.getLang(req).get("requiredfield")));
		}
		if (utils.isAjaxRequest(req)) {
			res.setStatus(model.containsAttribute("error") ? 400 : 200);
			return "space";
		} else {
			return "redirect:" + ADMINLINK;
		}
	}

	@PostMapping("/remove-space")
	public String removeSpace(@RequestParam String space, HttpServletRequest req, HttpServletResponse res) {
		Profile authUser = utils.getAuthUser(req);
		if (!StringUtils.isBlank(space) && !utils.isDefaultSpace(space) && utils.isAdmin(authUser)) {
			Sysprop s = utils.buildSpaceObject(space);
			pc.delete(s);
			authUser.getSpaces().remove(space);
			authUser.update();
			utils.removeSpaceFromCachedList(s);
			utils.triggerHookEvent("space.delete", s, req);
		}
		if (utils.isAjaxRequest(req)) {
			res.setStatus(200);
			return "space";
		} else {
			return "redirect:" + ADMINLINK;
		}
	}

	@PostMapping("/rename-space")
	public String renameSpace(@RequestParam String space,
			@RequestParam(required = false, defaultValue = "false") Boolean assigntoall,
			@RequestParam(required = false, defaultValue = "false") Boolean needsapproval,
			@RequestParam String newspace, HttpServletRequest req, HttpServletResponse res) {
		Profile authUser = utils.getAuthUser(req);
		Sysprop s = pc.read(utils.getSpaceId(space));
		if (s != null && !utils.isDefaultSpace(space) && utils.isAdmin(authUser)) {
			String origSpace = s.getId() + Para.getConfig().separator() + s.getName();
			String newSpace = s.getId() + Para.getConfig().separator() + newspace;
			if (!origSpace.equals(newSpace)) {
				s.setName(newspace);
				pc.updateAllPartially((toUpdate, pager) -> {
					String query = "properties.spaces:(\"" + origSpace + "\")";
					List<Profile> profiles = pc.findQuery(Utils.type(Profile.class), query, pager);
					profiles.stream().forEach(p -> {
						p.getSpaces().remove(origSpace);
						p.getSpaces().add(newSpace);
						Map<String, Object> profile = new HashMap<>();
						profile.put(Config._ID, p.getId());
						profile.put("spaces", p.getSpaces());
						toUpdate.add(profile);
					});
					return profiles;
				});
				pc.updateAllPartially((toUpdate, pager) -> {
					String query = "properties.space:(\"" + origSpace + "\")";
					List<Post> posts = pc.findQuery("", query, pager);
					posts.stream().forEach(p -> {
						Map<String, Object> post = new HashMap<>();
						post.put(Config._ID, p.getId());
						post.put("space", newSpace);
						toUpdate.add(post);
					});
					return posts;
				});
			}
			if (utils.isAutoAssignedSpace(s) ^ assigntoall) {
				s.setTags(assigntoall ? List.of("assign-to-all") : List.of());
				utils.assingSpaceToAllUsers(assigntoall ? s : null);
			}

			s.addProperty("posts_need_approval", needsapproval && CONF.postsNeedApproval());
			pc.update(s);
			utils.triggerHookEvent("space.rename", s, req);
			utils.getAllSpacesAdmin().stream().
					filter(ss -> ss.getId().equals(s.getId())).
					forEach(e -> {
						e.setName(s.getName());
						e.setTags(s.getTags());
						e.setProperties(s.getProperties());
					});
		}
		if (utils.isAjaxRequest(req)) {
			res.setStatus(200);
			return "space";
		} else {
			return "redirect:" + ADMINLINK;
		}
	}

	@PostMapping("/create-webhook")
	public String createWebhook(@RequestParam String targetUrl, @RequestParam(required = false) String type,
			@RequestParam Boolean json, @RequestParam Set<String> events, @RequestParam(required = false) String filter,
			HttpServletRequest req, Model model) {
		Profile authUser = utils.getAuthUser(req);
		if (Utils.isValidURL(targetUrl) && utils.isAdmin(authUser) && utils.isWebhooksEnabled()) {
			Webhook webhook = new Webhook(targetUrl);
			webhook.setCreate(events.contains("create"));
			webhook.setUpdate(events.contains("update"));
			webhook.setDelete(events.contains("delete"));
			webhook.setCreateAll(events.contains("createAll"));
			webhook.setUpdateAll(events.contains("updateAll"));
			webhook.setDeleteAll(events.contains("deleteAll"));
			webhook.setCustomEvents(events.stream().filter(e -> !Strings.CS.equalsAny(e,
					"create", "update", "delete", "createAll", "updateAll", "deleteAll")).collect(Collectors.toList()));
			if (utils.getCoreScooldTypes().contains(type)) {
				webhook.setTypeFilter(type);
			}
			webhook.setUrlEncoded(!json);
			webhook.setPropertyFilter(filter);
			webhook.resetSecret();
			pc.create(webhook);
			utils.triggerHookEvent("webhook.create", webhook, req);
		} else {
			model.addAttribute("error", Collections.singletonMap("targetUrl", utils.getLang(req).get("requiredfield")));
			return "base";
		}
		return "redirect:" + ADMINLINK + "/webhooks";
	}

	@PostMapping("/toggle-webhook")
	public String toggleWebhook(@RequestParam String id, HttpServletRequest req, HttpServletResponse res) {
		Profile authUser = utils.getAuthUser(req);
		if (!StringUtils.isBlank(id) && utils.isAdmin(authUser) && utils.isWebhooksEnabled()) {
			Webhook webhook = pc.read(id);
			if (webhook != null) {
				webhook.setActive(!webhook.getActive());
				pc.update(webhook);
				utils.triggerHookEvent("webhook.toggle", webhook, req);
			}
		}
		if (utils.isAjaxRequest(req)) {
			res.setStatus(200);
			return "base";
		} else {
			return "redirect:" + ADMINLINK + "/webhooks";
		}
	}

	@PostMapping("/delete-webhook")
	public String deleteWebhook(@RequestParam String id, HttpServletRequest req, HttpServletResponse res) {
		Profile authUser = utils.getAuthUser(req);
		if (!StringUtils.isBlank(id) && utils.isAdmin(authUser) && utils.isWebhooksEnabled()) {
			Webhook webhook = new Webhook();
			webhook.setId(id);
			pc.delete(webhook);
			utils.triggerHookEvent("webhook.delete", webhook, req);
		}
		if (utils.isAjaxRequest(req)) {
			res.setStatus(200);
			return "base";
		} else {
			return "redirect:" + ADMINLINK + "/webhooks";
		}
	}

	@PostMapping
	public String forceDelete(@RequestParam Boolean confirmdelete, @RequestParam String id, HttpServletRequest req) {
		Profile authUser = utils.getAuthUser(req);
		if (confirmdelete && utils.isAdmin(authUser)) {
			ParaObject object = pc.read(id);
			if (object != null) {
				object.delete();
				utils.triggerHookEvent("data.admin_delete", object, req);
				logger.info("{} #{} deleted {} #{}", authUser.getName(), authUser.getId(),
						object.getClass().getName(), object.getId());
			}
		}
		return "redirect:" + Optional.ofNullable(req.getParameter("returnto")).orElse(ADMINLINK);
	}

	@PostMapping("/clear-import-log")
	public String clearImportLog(HttpServletRequest req, HttpServletResponse res) {
		Profile authUser = utils.getAuthUser(req);
		if (utils.isAdmin(authUser)) {
			logger.info("Clearing import log entries...");
			List<String> toDelete = new LinkedList<>();
			pc.readEverything((pager) -> {
				pager.setSelect(Collections.singletonList(Config._ID));
				List<Sysprop> objects = pc.findQuery("scooldimport", "*", pager);
				toDelete.addAll(objects.stream().map(r -> r.getId()).collect(Collectors.toList()));
				return objects;
			});
			pc.deleteAll(toDelete);
		}
		if (utils.isAjaxRequest(req)) {
			res.setStatus(200);
			return "base";
		} else {
			return "redirect:" + ADMINLINK + "/backup-and-restore";
		}
	}

	@GetMapping(value = "/export", produces = "application/zip")
	public ResponseEntity<StreamingResponseBody> backup(HttpServletRequest req, HttpServletResponse response) {
		Profile authUser = utils.getAuthUser(req);
		if (!utils.isAdmin(authUser) || !CONF.dataImportExportEnabled()) {
			return new ResponseEntity<StreamingResponseBody>(HttpStatus.FORBIDDEN);
		}
		String fileName = App.identifier(CONF.paraAccessKey()) + "_" + Utils.formatDate("YYYYMMdd_HHmmss", Locale.US);
		utils.triggerHookEvent("data.export", null, req);
		response.setContentType("application/zip");
		response.setHeader("Content-Disposition", "attachment;filename=" + fileName + ".zip");
		return new ResponseEntity<StreamingResponseBody>(out -> {
			// Include stored fields even when they are JSON-ignored.
			ObjectWriter writer = JsonMapper.builder().disable(MapperFeature.USE_ANNOTATIONS).build().writer().
					without(SerializationFeature.INDENT_OUTPUT).
					without(JsonGenerator.Feature.AUTO_CLOSE_TARGET);
			try (ZipOutputStream zipOut = new ZipOutputStream(response.getOutputStream())) {
				long count = 0;
				int partNum = 0;
				// find all objects even if there are more than 10000 users in the system
				Pager pager = new Pager(1, "_docid", false, CONF.exportPageSize());
				List<ParaObject> objects;
				do {
					objects = pc.findQuery("", "*", pager);
					ZipEntry zipEntry = new ZipEntry(fileName + "_part" + (++partNum) + ".json");
					zipOut.putNextEntry(zipEntry);
					writer.writeValue(zipOut, objects.stream().
							map(object -> ParaObjectUtils.getAnnotatedFields(object, false)).collect(Collectors.toList()));
					count += objects.size();
				} while (!objects.isEmpty());
				// also export all uploaded files
				long ucount = loadBinaryFiles(zipOut);
				logger.info("Exported {} objects and {} files to {}. Downloaded by {} (pager.count={})", count, ucount,
						fileName + ".zip", authUser.getCreatorid() + " " + authUser.getName(), pager.getCount());
			} catch (final IOException e) {
				logger.error("Failed to export data.", e);
			}
		}, HttpStatus.OK);
	}

	@PostMapping("/import")
	public String restore(@RequestParam("file") MultipartFile file,
			@RequestParam(required = false, defaultValue = "false") Boolean isso,
			@RequestParam(required = false, defaultValue = "false") Boolean deleteall,
			HttpServletRequest req, HttpServletResponse res) {
		Profile authUser = utils.getAuthUser(req);
		if (!utils.isAdmin(authUser) || !CONF.dataImportExportEnabled()) {
			res.setStatus(HttpStatus.FORBIDDEN.value());
			return null;
		}
		String filename = file.getOriginalFilename();
		if (!Strings.CI.endsWith(filename, ".zip") && !Strings.CI.endsWith(filename, ".json")) {
			res.setStatus(400);
			return null;
		}
		Sysprop s = new Sysprop();
		s.setType("scooldimport");
		s.setCreatorid(authUser.getCreatorid());
		s.setName(authUser.getName());
		s.addProperty("status", "pending");
		s.addProperty("count", 0);
		s.addProperty("file", filename);
		Sysprop si = null;

		try (InputStream source = file.getInputStream();
				ImportArchive archive = new ImportArchive(source, Strings.CI.endsWith(filename, ".zip"), CONF, multipart)) {
			si = pc.create(s);
			if (si == null) {
				throw new IllegalStateException("Import task was not created.");
			}
			if (deleteall) {
				logger.info("Deleting all existing objects before import...");
				pc.readEverything((pager) -> {
					checkImport(archive);
					pager.setSelect(Collections.singletonList(Config._ID));
					List<Sysprop> objects = pc.findQuery("", "*", pager);
					pc.deleteAll(objects.stream().map(r -> r.getId()).collect(Collectors.toList()));
					return objects;
				});
			}
			importArchive(archive, filename, si, isso);
			archive.check();
			logger.info("Imported {} objects to {}. Executed by {}", si.getProperty("count"),
					CONF.paraAccessKey(), authUser.getCreatorid() + " " + authUser.getName());
			si.addProperty("status", "done");
			utils.triggerHookEvent("data.import", si, req);
		} catch (Exception e) {
			logger.warn("Import failed ({}).", e.getClass().getSimpleName());
			if (si != null) {
				si.addProperty("status", "failed");
			}
			res.setStatus(importFailureStatus(e));
			return null;
		} finally {
			if (si != null) {
				pc.updateAsync(si).join();
			}
		}
		return "redirect:" + ADMINLINK + "/backup-and-restore?success=true&imported=1";
	}

	private void checkImport(ImportArchive archive) {
		try {
			archive.check();
		} catch (IOException e) {
			throw new java.io.UncheckedIOException(e);
		}
	}

	private int importFailureStatus(Exception failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause instanceof ImportArchive.Rejected) {
				return ((ImportArchive.Rejected) cause).getStatus();
			}
			if (cause instanceof com.fasterxml.jackson.core.exc.StreamConstraintsException) {
				return 413;
			}
		}
		return failure instanceof IOException || failure instanceof ParseException ? 400 : 500;
	}

	@PostMapping("/set-theme")
	public String setTheme(@RequestParam String theme, @RequestParam String css, HttpServletRequest req) {
		Profile authUser = utils.getAuthUser(req);
		if (utils.isAdmin(authUser)) {
			utils.setCustomTheme(Utils.stripAndTrim(theme, "", true), css);
			utils.triggerHookEvent("theme.set", null, req);
		}
		return "redirect:" + ADMINLINK + "/themes";
	}

	@ResponseBody
	@PostMapping(path = "/generate-api-key", produces = MediaType.APPLICATION_JSON_VALUE)
	public ResponseEntity<Map<String, Object>> generateAPIKey(@RequestParam Integer validityHours,
			HttpServletRequest req, Model model) throws ParseException {
		Profile authUser = utils.getAuthUser(req);
		if (validityHours < 0) {
			validityHours = 0;
		} else if (validityHours > 2200) {
			validityHours = 2200;
		}
		Map<String, Object> data = utils.generateApiKey(authUser, validityHours, false);
		if (!data.isEmpty()) {
			utils.triggerHookEvent("api.token_create", authUser, req);
			return ResponseEntity.ok().body(data);
		}
		return ResponseEntity.status(403).build();
	}

	@ResponseBody
	@PostMapping(path = "/revoke-api-key", produces = MediaType.APPLICATION_JSON_VALUE)
	public ResponseEntity<?> revokeAPIKey(@RequestParam String jti, HttpServletRequest req, Model model) {
		Profile authUser = utils.getAuthUser(req);
		if (utils.isAdmin(authUser)) {
			utils.revokeApiKey(jti);
			utils.triggerHookEvent("api.token_revoke", null, req);
			return ResponseEntity.ok().build();
		}
		return ResponseEntity.status(403).build();
	}

	@PostMapping("/reindex")
	public String reindex(HttpServletRequest req, Model model) {
		if (utils.isAdmin(utils.getAuthUser(req))) {
			pc.rebuildIndexAsync();
			utils.triggerHookEvent("search.reindex", null, req);
			logger.info("Started rebuilding the search index for '{}'...", CONF.paraAccessKey());
		}
		return "redirect:" + ADMINLINK + "/environment?code=done&success=true";
	}

	@PostMapping("/save-config")
	public String saveConfig(@RequestParam String key, @RequestParam(defaultValue = "") String value,
			HttpServletRequest req, HttpServletResponse res) {
		Profile authUser = utils.getAuthUser(req);
		if (utils.isAdmin(authUser) && CONF.configEditingEnabled()) {
			if ("on".equals(value)) {
				value = "true";
			} else if ("true".equals(req.getParameter("isbool")) && StringUtils.isBlank(value)) {
				value = "false";
			}
			com.typesafe.config.Config modifiedConf = CONF.getConfig();
			String keyWithoutPrefix = Strings.CS.removeStart(key, CONF.getConfigRootPrefix() + ".");
			String keyWithPrefix = CONF.getConfigRootPrefix() + "." + keyWithoutPrefix;
			if (value != null && !StringUtils.isBlank(value)) {
				modifiedConf = modifiedConf.withValue(keyWithoutPrefix, CONF.parseConfigValue(keyWithoutPrefix, value));
				System.setProperty(keyWithPrefix, value);
			} else {
				modifiedConf = modifiedConf.withoutPath(keyWithoutPrefix);
				System.clearProperty(keyWithPrefix);
			}
			logger.info("Configuration property '{}' was modified by user {}.", key, authUser.getCreatorid());
			utils.triggerHookEvent("config.change", Map.of("key", key), req);
			CONF.overwriteConfig(modifiedConf);
			CONF.store();
			if (CONF.getParaAppSettings().containsKey(keyWithoutPrefix)) {
				pc.addAppSetting(keyWithoutPrefix, value);
			}
		}
		if (utils.isAjaxRequest(req)) {
			res.setStatus(200);
			return "base";
		} else {
			return "redirect:" + ADMINLINK + "/configuration";
		}
	}

	private void importArchive(ImportArchive archive, String filename, Sysprop si, boolean isso) throws Exception {
		Map<String, String> comments2authors = archive.mapping();
		Map<String, User> accounts2emails = archive.mapping();
		archive.read(filename, (name, input) -> {
			if (Strings.CI.endsWith(name, ".json")) {
				archive.json(input, objects -> {
					if (isso) {
						importFromSOArchiveSingle(name, objects, comments2authors, accounts2emails, si);
					} else {
						List<ParaObject> batch = new ArrayList<>();
						for (Map<String, Object> object : objects) {
							ParaObject converted = ParaObjectUtils.setAnnotatedFields(object);
							if (converted == null) {
								throw new IOException("Invalid import object.");
							}
							batch.add(rewriteUploadUrls(converted));
						}
						createImportBatch(batch);
						si.addProperty("count", Math.addExact((int) si.getProperty("count"), batch.size()));
					}
					archive.check();
					pc.updateAsync(si).join();
				});
			}
			// ImportArchive drains ignored binary entries through the same byte limits.
		});
		if (isso) {
			updateSOCommentAuthors(comments2authors, archive);
			archive.check();
			updateSOUserAccounts(accounts2emails, archive);
		}
	}

	private void createImportBatch(List<ParaObject> batch) {
		// In Lambda mode ParaClient submits the write without returning stored objects.
		// Otherwise, wait for this batch so pending client requests stay bounded.
		List<ParaObject> result = pc.createAllAsync(batch).join();
		if (Para.getConfig().executorServiceEnabled() && (result == null || result.size() != batch.size())) {
			throw new IllegalStateException("Import batch was not fully acknowledged.");
		}
	}

	private long loadBinaryFiles(ZipOutputStream zipOut) throws IOException {
		return 0;
	}

	private ParaObject rewriteUploadUrls(ParaObject po) {
		if (po instanceof Post && Strings.CS.contains(((Post) po).getBody(), "/upload/files/")) {
			Matcher m = uploadsRegex.matcher(((Post) po).getBody());
			StringBuffer sb = new StringBuffer(((Post) po).getBody().length()); // StringBuilder is Java 9+
			while (m.find()) {
				m.appendReplacement(sb, Matcher.quoteReplacement(CONF.serverUrl()
						+ CONF.serverContextPath() + "/upload/files/"));
			}
			m.appendTail(sb);
			((Post) po).setBody(sb.toString());
		}
		return po;
	}

	private List<ParaObject> importFromSOArchiveSingle(String fileName, List<Map<String, Object>> objs,
			Map<String, String> comments2authors, Map<String, User> accounts2emails, Sysprop si) throws ParseException {
		List<ParaObject> toImport = new LinkedList<>();
		switch (fileName) {
			case "posts.json":
				importPostsFromSO(objs, toImport, si);
				break;
			case "tags.json":
				importTagsFromSO(objs, toImport, si);
				break;
			case "comments.json":
				importCommentsFromSO(objs, toImport, comments2authors, si);
				break;
			case "users.json":
				importUsersFromSO(objs, toImport, accounts2emails, si);
				break;
			case "users2badges.json":
				// nice to have...
				break;
			case "accounts.json":
				importAccountsFromSO(objs, accounts2emails);
				break;
			default:
				break;
		}
		return toImport;
	}

	private void importPostsFromSO(List<Map<String, Object>> objs, List<ParaObject> toImport, Sysprop si)
			throws ParseException {
		// IN PRO: rewrite all image links to relative local URLs
		logger.info("Importing {} posts...", objs.size());
		int imported = 0;
		for (Map<String, Object> obj : objs) {
			Post p;
			if (Strings.CI.equalsAny((String) obj.get("postType"), "question", "article")) {
				p = new Question();
				p.setTitle((String) obj.get("title"));
				String t = StringUtils.trimToEmpty(StringUtils.stripStart(StringUtils.stripEnd((String) obj.
						getOrDefault("tags", ""), "|"), "|"));
				p.setTags(Arrays.asList(t.split("\\|")));
				p.setAnswercount(((Integer) obj.getOrDefault("answerCount", 0)).longValue());
				p.setViewcount(((Integer) obj.getOrDefault("viewCount", 0)).longValue());
				Integer answerId = (Integer) obj.getOrDefault("acceptedAnswerId", null);
				p.setAnswerid(answerId != null ? "post_" + answerId : null);
			} else if ("answer".equalsIgnoreCase((String) obj.get("postType"))) {
				p = new Reply();
				Integer parentId = (Integer) obj.getOrDefault("parentId", null);
				p.setParentid(parentId != null ? "post_" + parentId : null);
			} else {
				continue;
			}
			p.setId("post_" + (Integer) obj.getOrDefault("id", Utils.getNewId()));
			p.setBody((String) obj.get("bodyMarkdown"));
			p.setSpace((String) obj.getOrDefault("space", Post.DEFAULT_SPACE)); // optional

			// Rewrite all links to https://stackoverflowteams.com to /upload/files/...
			Matcher m = stackoverflowLinksRegex.matcher(p.getBody());
			StringBuffer sb = new StringBuffer(p.getBody().length());
			while (m.find()) {
				String g2 = Optional.ofNullable(m.group(2)).orElse("");
				String fileName = StringUtils.substringBeforeLast(g2.replaceAll("-", ""), ".");
				String ext = StringUtils.substringAfterLast(g2, ".");
				ext = StringUtils.isBlank(ext) ? "" : "." + ext;
				m.appendReplacement(sb, Matcher.quoteReplacement(CONF.serverUrl() + CONF.serverContextPath() +
						"/upload/files/" + fileName + ext));
			}
			m.appendTail(sb);
			// convert [![Title][N]][N] → [![Title][N]](N) so inline images render correctly
			Matcher rm = refImageLinkRegex.matcher(sb.toString());
			StringBuffer sb2 = new StringBuffer(sb.length());
			while (rm.find()) {
				rm.appendReplacement(sb2, Matcher.quoteReplacement(rm.group(1) +
						rm.group(2).replace('[', '(').replace(']', ')')));
			}
			rm.appendTail(sb2);

			p.setBody(sb2.toString());
			p.setVotes((Integer) obj.getOrDefault("score", 0));
			p.setTimestamp(DateUtils.parseDate((String) obj.get("creationDate"), soDateFormat1, soDateFormat2).getTime());
			Integer creatorId = (Integer) obj.getOrDefault("ownerUserId", null);
			if (creatorId == null || creatorId == -1) {
				p.setCreatorid(utils.getSystemUser().getId());
			} else {
				p.setCreatorid(Profile.id("user_" + creatorId)); // add prefix to avoid conflicts
			}
			toImport.add(p);
			imported++;
			if (toImport.size() >= CONF.importBatchSize()) {
				createImportBatch(List.copyOf(toImport));
				toImport.clear();
			}
		}
		if (!toImport.isEmpty()) {
			createImportBatch(List.copyOf(toImport));
			toImport.clear();
		}
		si.addProperty("count", ((int) si.getProperty("count")) + imported);
	}

	private void importTagsFromSO(List<Map<String, Object>> objs, List<ParaObject> toImport, Sysprop si) {
		logger.info("Importing {} tags...", objs.size());
		int imported = 0;
		for (Map<String, Object> obj : objs) {
			Tag t = new Tag((String) obj.get("name"));
			t.setCount((Integer) obj.getOrDefault("count", 0));
			toImport.add(t);
			imported++;
			if (toImport.size() >= CONF.importBatchSize()) {
				createImportBatch(List.copyOf(toImport));
				toImport.clear();
			}
		}
		if (!toImport.isEmpty()) {
			createImportBatch(List.copyOf(toImport));
			toImport.clear();
		}
		si.addProperty("count", ((int) si.getProperty("count")) + imported);
	}

	private void importCommentsFromSO(List<Map<String, Object>> objs, List<ParaObject> toImport,
			Map<String, String> comments2authors, Sysprop si) throws ParseException {
		logger.info("Importing {} comments...", objs.size());
		int imported = 0;
		for (Map<String, Object> obj : objs) {
			Comment c = new Comment();
			c.setId("comment_" + (Integer) obj.get("id"));
			c.setComment((String) obj.get("text"));
			Integer parentId = (Integer) obj.getOrDefault("postId", null);
			c.setParentid(parentId != null ? "post_" + parentId : null);
			c.setTimestamp(DateUtils.parseDate((String) obj.get("creationDate"), soDateFormat1, soDateFormat2).getTime());
			Integer creatorId = (Integer) obj.getOrDefault("userId", null);
			String creatorDisplayName = (String) obj.getOrDefault("userDisplayName", null);
			if (creatorId == null && !StringUtils.isBlank(creatorDisplayName)) {
				c.setAuthorName(creatorDisplayName);
			} else {
				String userid = "user_" + creatorId;
				c.setCreatorid(creatorId != null ? Profile.id(userid) : utils.getSystemUser().getId());
				comments2authors.put(c.getId(), userid);
			}
			toImport.add(c);
			imported++;
			if (toImport.size() >= CONF.importBatchSize()) {
				createImportBatch(List.copyOf(toImport));
				toImport.clear();
			}
		}
		if (!toImport.isEmpty()) {
			createImportBatch(List.copyOf(toImport));
			toImport.clear();
		}
		si.addProperty("count", ((int) si.getProperty("count")) + imported);
	}

	@SuppressWarnings("unchecked")
	private void importUsersFromSO(List<Map<String, Object>> objs, List<ParaObject> toImport,
			Map<String, User> accounts2emails, Sysprop si) throws ParseException {
		logger.info("Importing {} users...", objs.size());
		int imported = 0;
		for (Map<String, Object> obj : objs) {
			User u = new User();
			u.setId("user_" + (Integer) obj.get("id"));
			u.setTimestamp(DateUtils.parseDate((String) obj.get("creationDate"), soDateFormat1, soDateFormat2).getTime());
			u.setActive(true);
			u.setCreatorid(((Integer) obj.get("accountId")).toString());
			u.setGroups("admin".equalsIgnoreCase((String) obj.get("userTypeId"))
					? User.Groups.ADMINS.toString() :
					("mod".equalsIgnoreCase((String) obj.get("userTypeId")) ?
							User.Groups.MODS.toString() : User.Groups.USERS.toString()));
			u.setEmail(u.getId() + "@scoold.com");
			u.setIdentifier(u.getEmail());
			u.setName((String) obj.get("realName"));
			String lastLogin = (String) obj.get("lastLoginDate");
			u.setUpdated(StringUtils.isBlank(lastLogin) ? null :
					DateUtils.parseDate(lastLogin, soDateFormat1, soDateFormat2).getTime());
			u.setPicture((String) obj.get("profileImageUrl"));

			Sysprop s = new Sysprop();
			s.setId(u.getIdentifier());
			s.setName(Config._IDENTIFIER);
			s.setCreatorid(u.getId());
			String password = (String) obj.getOrDefault("passwordHash", UUID.randomUUID().toString()); // bcrypt too slow here!
			if (!StringUtils.isBlank(password)) {
				s.addProperty(Config._PASSWORD, password);
				u.setPassword(password);
			}

			Profile p = Profile.fromUser(u);
			p.setVotes((Integer) obj.get("reputation"));
			p.setAboutme((String) obj.getOrDefault("title", ""));
			p.setLastseen(u.getUpdated());
			p.setSpaces(new HashSet<String>((List<String>) obj.getOrDefault("spaces", List.of(Post.DEFAULT_SPACE))));
			toImport.add(u);
			toImport.add(p);
			toImport.add(s);
			imported += 2;

			User cachedUser = accounts2emails.get(u.getCreatorid());
			if (cachedUser == null) {
				User cu = new User(u.getId());
				accounts2emails.put(u.getCreatorid(), cu);
			} else {
				cachedUser.setId(u.getId());
				accounts2emails.put(u.getCreatorid(), cachedUser);
			}

			if (toImport.size() >= CONF.importBatchSize()) {
				createImportBatch(List.copyOf(toImport));
				toImport.clear();
			}
		}
		if (!toImport.isEmpty()) {
			createImportBatch(List.copyOf(toImport));
			toImport.clear();
		}
		si.addProperty("count", ((int) si.getProperty("count")) + imported);
	}

	private void importAccountsFromSO(List<Map<String, Object>> objs, Map<String, User> accounts2emails) {
		logger.info("Importing {} accounts...", objs.size());
		for (Map<String, Object> obj : objs) {
			String accountId = ((Integer) obj.get("accountId")).toString();
			String email = (String) obj.get("verifiedEmail");
			User cachedUser = accounts2emails.get(accountId);
			if (cachedUser == null) {
				User cu = new User();
				cu.setEmail(email);
				cu.setIdentifier(email);
				accounts2emails.put(accountId, cu);
			} else {
				cachedUser.setEmail(email);
				cachedUser.setIdentifier(email);
				accounts2emails.put(accountId, cachedUser);
			}
		}
	}

	private void updateSOCommentAuthors(Map<String, String> comments2authors, ImportArchive archive) throws IOException {
		logger.info("Importing {} comment authors...", comments2authors.size());
		var entries = comments2authors.entrySet().iterator();
		while (entries.hasNext()) {
			archive.check();
			List<Map.Entry<String, String>> batch = new ArrayList<>();
			while (entries.hasNext() && batch.size() < CONF.importBatchSize()) {
				batch.add(entries.next());
			}
			patchSOCommentAuthors(batch);
		}
	}

	private void patchSOCommentAuthors(List<Map.Entry<String, String>> batch) {
		Map<String, ParaObject> authors = pc.readAll(batch.stream().map(Map.Entry::getValue)
				.filter(id -> !id.equals("user_null")).distinct().toList()).stream()
				.collect(Collectors.toMap(ParaObject::getId, author -> author));
		List<Map<String, String>> patches = new ArrayList<>();
		for (Map.Entry<String, String> entry : batch) {
			Map<String, String> patch = new HashMap<>();
			patch.put(Config._ID, entry.getKey());
			if (authors.containsKey(entry.getValue())) {
				patch.put("authorName", authors.get(entry.getValue()).getName());
			}
			patches.add(patch);
		}
		pc.invokePatchAsync("_batch", patches, Map.class).join();
	}

	private void updateSOUserAccounts(Map<String, User> accounts2emails, ImportArchive archive) throws IOException {
		logger.info("Importing {} account details...", accounts2emails.size());
		List<Map<String, String>> toPatch = new LinkedList<>();
		for (Map.Entry<String, User> entry : accounts2emails.entrySet()) {
			archive.check();
			User u = entry.getValue();
			Map<String, String> user = new HashMap<>();
			user.put(Config._ID, u.getId());
			user.put(Config._EMAIL, u.getEmail());
			user.put(Config._IDENTIFIER, u.getEmail());
			toPatch.add(user);
			if (toPatch.size() >= CONF.importBatchSize()) {
				pc.invokePatchAsync("_batch", List.copyOf(toPatch), Map.class).join();
				toPatch.clear();
			}
		}
		if (!toPatch.isEmpty()) {
			pc.invokePatchAsync("_batch", List.copyOf(toPatch), Map.class).join();
			toPatch.clear();
		}
	}

	private List<Sysprop> getSpaces(Pager itemcount) {
		Set<Sysprop> spaces = utils.getAllSpacesAdmin();
		itemcount.setCount(spaces.size());
		LinkedList<Sysprop> list = new LinkedList<>(spaces.stream().
				filter(s -> !utils.isDefaultSpace(s.getName())).collect(Collectors.toList()));
		if (itemcount.getPage() <= 1) {
			list.addFirst(utils.buildSpaceObject("default"));
		}
		return list;
	}

	/**
	 * Parses the Maven license plugin output file into structured license entries.
	 * @return a list of maps with keys: licenses, name, gav, url (all HTML-escaped)
	 */
	private List<Map<String, Object>> readLicenses() {
		List<Map<String, Object>> entries = new ArrayList<>();
		try (InputStream ins = getClass().getClassLoader().getResourceAsStream("licenses/third-party.txt")) {
			if (ins == null) {
				return entries;
			}
			String text = new String(ins.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
			for (String line : text.split("\\R")) {
				String trimmed = line.trim();
				if (trimmed.isEmpty() || trimmed.charAt(0) != '(') {
					continue;
				}
				// the trailing "(groupId:artifactId:version - url)" block
				int lastOpen = trimmed.lastIndexOf('(');
				int lastClose = trimmed.lastIndexOf(')');
				if (lastOpen < 0 || lastClose < lastOpen) {
					continue;
				}
				String coords = trimmed.substring(lastOpen + 1, lastClose);
				String remainder = trimmed.substring(0, lastOpen).trim();
				// collect all leading, balanced "(license)" groups (they may nest)
				List<String> licenseNames = new ArrayList<>();
				int pos = 0;
				while (pos < remainder.length() && remainder.charAt(pos) == '(') {
					int depth = 0;
					int j = pos;
					while (j < remainder.length()) {
						char c = remainder.charAt(j);
						if (c == '(') {
							depth++;
						} else if (c == ')' && --depth == 0) {
							j++;
							break;
						}
						j++;
					}
					if (depth != 0) {
						break;
					}
					licenseNames.add(remainder.substring(pos + 1, j - 1).trim());
					pos = j;
					while (pos < remainder.length() && Character.isWhitespace(remainder.charAt(pos))) {
						pos++;
					}
				}
				String name = remainder.substring(pos).trim();
				if (name.isEmpty()) {
					continue;
				}
				String gav = coords;
				String url = "";
				int sep = coords.indexOf(" - ");
				if (sep > 0) {
					gav = coords.substring(0, sep);
					url = coords.substring(sep + 3);
				}
				Map<String, Object> entry = new HashMap<>();
				entry.put("licenses", String.join(", ", licenseNames));
				entry.put("name", name);
				entry.put("gav", gav);
				entry.put("url", url);
				entries.add(entry);
			}
		} catch (IOException ex) {
			logger.warn("Unable to read the third-party licenses file.", ex);
		}
		return entries;
	}
}
