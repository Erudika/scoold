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
import com.erudika.para.core.Address;
import com.erudika.para.core.User;
import com.erudika.para.core.utils.Config;
import com.erudika.para.core.utils.Pager;
import com.erudika.para.core.utils.Para;
import com.erudika.para.core.utils.ParaObjectUtils;
import com.erudika.para.core.utils.RateLimiter;
import com.erudika.para.core.utils.Utils;
import com.erudika.scoold.ScooldConfig;
import static com.erudika.scoold.ScooldServer.QUESTIONSLINK;
import static com.erudika.scoold.ScooldServer.SIGNINLINK;
import com.erudika.scoold.core.Comment;
import com.erudika.scoold.core.Post;
import com.erudika.scoold.core.Profile;
import com.erudika.scoold.core.Profile.Badge;
import com.erudika.scoold.core.Question;
import com.erudika.scoold.core.Reply;
import com.erudika.scoold.core.Report;
import com.erudika.scoold.core.Revision;
import com.erudika.scoold.core.UnapprovedQuestion;
import com.erudika.scoold.core.UnapprovedReply;
import com.erudika.scoold.utils.AntiSpamUtils;
import com.erudika.scoold.utils.DashboardService;
import com.erudika.scoold.utils.ScooldUtils;
import com.erudika.scoold.utils.SearchUtils;
import com.erudika.scoold.utils.avatars.AvatarFormat;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.Set;
import org.apache.commons.beanutils.BeanUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.hc.core5.http.HttpHeaders;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 *
 * @author Alex Bogdanovski [alex@erudika.com]
 */
@Controller
@RequestMapping("/question")
public class QuestionController {

	public static final Logger logger = LoggerFactory.getLogger(QuestionController.class);
	private static final ScooldConfig CONF = ScooldUtils.getConfig();

	private final ScooldUtils utils;
	private final ParaClient pc;
	private final DashboardService dashboard;
	private final RateLimiter replyLimiter;

	public QuestionController(ScooldUtils utils, DashboardService dashboard) {
		this.utils = utils;
		this.pc = utils.getParaClient();
		this.dashboard = dashboard;
		this.replyLimiter = Para.createRateLimiter(2, 50, 100);
	}

	@GetMapping({"/{id}", "/{id}/{title}", "/{id}/{title}/*"})
	public String get(@PathVariable String id, @PathVariable(required = false) String title,
			@RequestParam(required = false) String sortby, HttpServletRequest req, HttpServletResponse res, Model model) {

		Post showPost = pc.read(id);
		if (showPost == null || !ParaObjectUtils.typesMatch(showPost)) {
			return "redirect:" + QUESTIONSLINK;
		}
		Profile authUser = utils.getAuthUser(req);
		if (!utils.canAccessSpace(authUser, showPost.getSpace())) {
			return "redirect:" + (utils.isDefaultSpacePublic() || utils.isAuthenticated(req) ?
					QUESTIONSLINK : SIGNINLINK + "?returnto=" + req.getRequestURI());
		} else if (!utils.isDefaultSpace(showPost.getSpace()) && pc.read(utils.getSpaceId(showPost.getSpace())) == null) {
			showPost.setSpace(Post.DEFAULT_SPACE);
			pc.update(showPost);
		}

		if ((showPost.isUnapprovedQuestion() || showPost.isUnapprovedReply()) &&
				!(utils.isMine(showPost, authUser) || utils.isMod(authUser))) {
			return "redirect:" + QUESTIONSLINK;
		}

		Pager itemcount = utils.getPager("page", req);
		itemcount.setSortby("newest".equals(sortby) ? "timestamp" : "votes");
		List<Reply> answerslist = getAllAnswers(authUser, showPost, itemcount, req);
		showPost.setAnswercount(itemcount.getCount()); // autocorrect answer count
		LinkedList<Post> allPosts = new LinkedList<Post>();
		allPosts.add(showPost);
		allPosts.addAll(answerslist);
		utils.getProfiles(allPosts);
		utils.getComments(allPosts);
		utils.getLinkedComment(showPost, req);
		utils.getVotes(allPosts, authUser);
		if (utils.updateViewCount(showPost, req, res)) {
			dashboard.recordQuestionView();
		}

		model.addAttribute("path", "question.vm");
		model.addAttribute("title", showPost.getTitle());
		model.addAttribute("description", Utils.abbreviate(Utils.stripAndTrim(showPost.getBody(), " "), 195));
		model.addAttribute("keywords", showPost.getTagsString());
		model.addAttribute("itemcount", itemcount);
		model.addAttribute("showPost", allPosts.removeFirst());
		model.addAttribute("answerslist", allPosts);
		model.addAttribute("similarquestions", utils.getSimilarPosts(showPost, authUser, new Pager(10)));
		model.addAttribute("maxCommentLength", CONF.maxCommentLength());
		model.addAttribute("includeLocatorScripts", utils.isNearMeFeatureEnabled());
		model.addAttribute("includeEmojiPicker", true);
		model.addAttribute("maxCommentLengthError", Utils.formatMessage(utils.getLang(req).get("maxlength"),
				CONF.maxCommentLength()));
		if (showPost.getAuthor() != null) {
			model.addAttribute("ogimage", utils.getFullAvatarURL(showPost.getAuthor(), AvatarFormat.Profile));
		}
		triggerQuestionViewEvent(showPost, req);
		return "base";
	}

	@PostMapping("/{id}/edit")
	public String edit(@PathVariable String id, @RequestParam(required = false) String title,
			@RequestParam(required = false) String body, @RequestParam(required = false) String tags,
			@RequestParam(required = false) String location, @RequestParam(required = false) String latlng,
			@RequestParam(required = false) String space, HttpServletRequest req, HttpServletResponse res, Model model) {

		Post showPost = pc.read(id);
		Profile authUser = utils.getAuthUser(req);
		if (!utils.canEditParentPost(authUser, showPost)) {
			if (utils.isAjaxRequest(req)) {
				res.setStatus(400);
				return "blank";
			} else {
				return "redirect:" + req.getRequestURI(); // + "/edit-post-12345" ?
			}
		}
		boolean isQuestion = !showPost.isReply();
		Set<String> addedTags = new HashSet<>();
		Post beforeUpdate = null;
		try {
			beforeUpdate = (Post) BeanUtils.cloneBean(showPost);
		} catch (Exception ex) {
			logger.error(null, ex);
		}

		// body can be blank
		showPost.setBody(body);
		showPost.setLocation(location);
		showPost.setAuthor(authUser);
		if (isQuestion) {
			if (StringUtils.length(title) > 2) {
				showPost.setTitle(title);
			}
			addedTags = updateTags(showPost, tags);
			updateSpaces(showPost, authUser, space, req);
		}
		//note: update only happens if something has changed
		if (!showPost.equals(beforeUpdate)) {
			// create revision manually
			if (showPost.hasUpdatedContent(beforeUpdate)) {
				Revision.checkForMissingOriginalRevision(beforeUpdate);
				Revision.createRevisionFromPost(showPost, false);
			}
			updatePost(showPost, authUser, req);
			updateLocation(showPost, beforeUpdate, authUser, location, latlng);
			utils.addBadgeOnce(authUser, Badge.EDITOR, true);
			utils.triggerHookEvent("question.update", showPost, req);
			if (req.getParameter("notificationsDisabled") == null) {
				utils.sendUpdatedFavTagsNotifications(showPost, new ArrayList<>(addedTags), req);
			}
		}
		model.addAttribute("post", showPost);
		if (utils.isAjaxRequest(req)) {
			res.setStatus(200);
			res.setContentType("application/json");
			try {
				res.getWriter().println("{\"url\":\"" + getPostLink(showPost) + "\"}");
			} catch (IOException ex) { }
			return "blank";
		} else {
			return "redirect:" + showPost.getPostLinkForRedirect();
		}
	}

	@PostMapping({"/{id}", "/{id}/{title}", "/{id}/{title}/write"})
	public String reply(@PathVariable String id, @PathVariable(required = false) String title,
			@RequestParam(required = false) Boolean emailme,
			@RequestParam(required = false, defaultValue = "false") Boolean anonymous,
			HttpServletRequest req, HttpServletResponse res, Model model) {
		Post showPost = pc.read(id);
		Profile authUser = utils.getAuthUser(req);
		if (anonymous) {
			authUser = utils.getAnonAuthUser();
		}
		if (authUser == null || showPost == null || !utils.canAccessSpace(authUser, showPost.getSpace())) {
			if (utils.isAjaxRequest(req)) {
				res.setStatus(400);
				return "base";
			} else {
				return "redirect:" + QUESTIONSLINK + "/" + id;
			}
		}
		if (emailme != null) {
			followPost(showPost, authUser, emailme);
		} else if (!showPost.isClosed() && !showPost.isReply()) {
			//create new answer
			boolean needsApproval = CONF.answersNeedApproval() && utils.postsNeedApproval(req) && utils.userNeedsApproval(authUser);
			Reply answer = utils.populate(req, needsApproval ? new UnapprovedReply() : new Reply(), "body");
			Map<String, String> error = validateReply(answer, req);
			answer = handleSpam(answer, authUser, error, req);
			if (utils.isAllowedToPostOrLimited(replyLimiter, authUser, error, req) && error.isEmpty()) {
				answer.setTitle(showPost.getTitle());
				answer.setCreatorid(authUser.getId());
				answer.setParentid(showPost.getId());
				answer.setSpace(showPost.getSpace());
				answer.setAuthor(authUser);
				answer.setAnonymous(anonymous && utils.isAuthenticated(req) && utils.isAnonymityEnabled());
				addRepOnReplyOnce(showPost, authUser, false);
				answer.create();
				dashboard.recordContribution(authUser);

				showPost.setAnswercount(showPost.getAnswercount() + 1);
				showPost.setLastactivity(System.currentTimeMillis());
				if (showPost.getAnswercount() >= CONF.maxRepliesPerPost()) {
					showPost.setCloserid("0");
				}
				// update without adding revisions
				pc.update(showPost);
				utils.addBadge(authUser, Badge.EUREKA, answer.getCreatorid().equals(showPost.getCreatorid()));
				//answer.setAuthor(authUser);
				model.addAttribute("showPost", showPost);
				model.addAttribute("answerslist", Collections.singletonList(answer));
				// send email to the question author
				utils.sendReplyNotifications(showPost, answer, needsApproval, req);
				model.addAttribute("newpost", getNewAnswerPayload(answer, req));
			} else {
				model.addAttribute("error", error);
				model.addAttribute("path", "question.vm");
				utils.rateLimitErrorHandler(error, req, res);
			}
			return "reply";
		} else {
			model.addAttribute("error", Map.of("error", "Parent post doesn't exist or cannot have children."));
		}
		if (utils.isAjaxRequest(req)) {
			res.setStatus(200);
			return "reply";
		} else {
			return "redirect:" + QUESTIONSLINK + "/" + id;
		}
	}

	@PostMapping("/{id}/approve")
	public String modApprove(@PathVariable String id, HttpServletRequest req) {
		Post showPost = pc.read(id);
		Profile authUser = utils.getAuthUser(req);
		if (utils.isMod(authUser) && utils.canAccessParentPost(authUser, showPost)) {
			if (showPost instanceof UnapprovedQuestion) {
				showPost.setType(Utils.type(Question.class));
				showPost.setApprovedby(authUser);
				pc.create(showPost);
				// this notification here is redundant
				//utils.sendNewPostNotifications(showPost, req);
				utils.triggerHookEvent("question.approve", showPost, req);
			} else if (showPost instanceof UnapprovedReply) {
				showPost.setType(Utils.type(Reply.class));
				showPost.setApprovedby(authUser);
				addRepOnReplyOnce(pc.read(showPost.getParentid()), (Profile) pc.read(showPost.getCreatorid()), true);
				pc.create(showPost);
				utils.triggerHookEvent("answer.approve", showPost, req);
			}
			utils.deleteReportsAfterModAction(showPost);
		}
		return "redirect:" + (utils.canAccessParentPost(authUser, showPost) ? showPost.getPostLinkForRedirect() : QUESTIONSLINK);
	}

	@PostMapping("/{id}/approve/{answerid}")
	public String approve(@PathVariable String id, @PathVariable String answerid, HttpServletRequest req) {
		Post showPost = pc.read(id);
		Profile authUser = utils.getAuthUser(req);
		if (!utils.canEditParentPost(authUser, showPost) || showPost.isReply()) {
			return "redirect:" + req.getRequestURI();
		}
		if (answerid != null && utils.canApproveReply(showPost, authUser)) {
			Object answerObject = pc.read(answerid);
			Reply answer = answerObject instanceof Reply ? (Reply) answerObject : null;

			if (answer != null && answer.isReply() && Objects.equals(showPost.getId(), answer.getParentid())) {
				if (!StringUtils.isBlank(showPost.getAnswerid()) && !answerid.equals(showPost.getAnswerid())) {
					Object previous = pc.read(showPost.getAnswerid());
					if (!(previous instanceof Reply) ||
							!Objects.equals(showPost.getId(), ((Reply) previous).getParentid())) {
						return "redirect:" + showPost.getPostLinkForRedirect();
					}
				}
				Profile author = pc.read(answer.getCreatorid());
				if (author != null && utils.isAuthenticated(req)) {
					boolean samePerson = author.equals(authUser);

					if (answerid.equals(showPost.getAnswerid())) {
						// Answer approved award - UNDO
						unApproveAnswer(authUser, author, showPost);
					} else {
						// fixes https://github.com/Erudika/scoold/issues/370
						if (!StringUtils.isBlank(showPost.getAnswerid())) {
							Reply prevAnswer = (Reply) pc.read(showPost.getAnswerid());
							Profile prevAuthor = pc.read(Optional.ofNullable(prevAnswer).
									orElse(new Reply()).getCreatorid());
							unApproveAnswer(authUser, prevAuthor, showPost);
						}
						// Answer approved award - GIVE
						showPost.setAnswerid(answerid);
						showPost.setApprovalTimestamp(Utils.timestamp());
						if (!samePerson) {
							author.addRep(CONF.answerApprovedRewardAuthor());
							authUser.addRep(CONF.answerApprovedRewardVoter());
							utils.addBadgeOnce(authUser, Badge.NOOB, true);
							pc.updateAll(Arrays.asList(author, authUser));
						}
						utils.triggerHookEvent("answer.accept",
								getAcceptedAnswerPayload(showPost, answer, authUser, author), req);
					}
					showPost.update();
				}
			}
		}
		return "redirect:" + showPost.getPostLinkForRedirect();
	}

	@PostMapping("/{id}/close")
	public String close(@PathVariable String id, HttpServletRequest req) {
		Post showPost = pc.read(id);
		Profile authUser = utils.getAuthUser(req);
		if (!utils.canAccessParentPost(authUser, showPost)) {
			return "redirect:" + req.getRequestURI();
		}
		if (utils.isMod(authUser) && !showPost.isReply()) {
			if (showPost.isClosed()) {
				showPost.setCloserid("");
			} else {
				showPost.setCloserid(authUser.getId());
				utils.triggerHookEvent("question.close", showPost, req);
			}
			showPost.update();
		}
		return "redirect:" + showPost.getPostLinkForRedirect();
	}

	@PostMapping("/{id}/make-comment/{answerid}")
	public String makeComment(@PathVariable String id, @PathVariable String answerid, HttpServletRequest req) {
		Post question = pc.read(id);
		Post answer = pc.read(answerid);
		Profile authUser = utils.getAuthUser(req);
		if (!utils.canAccessParentPost(authUser, question) || !utils.canAccessParentPost(authUser, answer)
				|| question.isReply() || !answer.isReply() || !Objects.equals(question.getId(), answer.getParentid())) {
			return "redirect:" + req.getRequestURI();
		}
		if (utils.isMod(authUser) && answer.isReply()) {
			Profile author = pc.read(answer.getCreatorid());
			Comment c = new Comment();
			c.setParentid(answer.getParentid());
			c.setComment(answer.getBody());
			c.setCreatorid(answer.getCreatorid());
			c.setAuthorName(Optional.ofNullable(author).orElse(authUser).getName());
			c = pc.create(c);
			if (c != null) {
				question.addCommentId(c.getId());
				question.setAnswercount(question.getAnswercount() - 1);
				pc.update(question);
				answer.delete();
				utils.triggerHookEvent("question.convert", question, req);
				return "redirect:" + question.getPostLinkForRedirect();
			}
		}
		return "redirect:" + QUESTIONSLINK + "/" + answer.getParentid();
	}

	@PostMapping("/{id}/restore/{revisionid}")
	public String restore(@PathVariable String id, @PathVariable String revisionid, HttpServletRequest req) {
		Post showPost = pc.read(id);
		Profile authUser = utils.getAuthUser(req);
		if (!utils.canEditParentPost(authUser, showPost)) {
			return "redirect:" + req.getRequestURI();
		}
		if (showPost.restoreRevision(revisionid, req)) {
			utils.addBadge(authUser, Badge.BACKINTIME, true);
		}
		return "redirect:" + showPost.getPostLinkForRedirect();
	}

	@PostMapping("/{id}/delete")
	public String delete(@PathVariable String id, HttpServletRequest req, Model model) {
		Post showPost = pc.read(id);
		Profile authUser = utils.getAuthUser(req);
		if (!utils.canEditParentPost(authUser, showPost)) {
			return "redirect:" + req.getRequestURI();
		}
		if (!showPost.isReply()) {
			if ((utils.isMine(showPost, authUser) && utils.canDelete(showPost, authUser)) || utils.isMod(authUser)) {
				utils.deleteReportsAfterModAction(showPost);
				showPost.delete();
				utils.triggerHookEvent("question.delete", showPost, req);
				model.addAttribute("deleted", true);
				return "redirect:" + QUESTIONSLINK + "?success=true&code=16";
			}
		} else if (showPost.isReply()) {
			Post parent = pc.read(showPost.getParentid());
			if ((utils.isMine(showPost, authUser) && utils.canDelete(showPost, authUser, parent.getAnswerid())) ||
					utils.isMod(authUser)) {
				parent.setAnswercount(parent.getAnswercount() - 1);
				parent.setAnswerid(showPost.getId().equals(parent.getAnswerid()) ? "" : parent.getAnswerid());
				parent.update();
				utils.deleteReportsAfterModAction(showPost);
				showPost.delete();
				utils.triggerHookEvent("answer.delete", showPost, req);
				model.addAttribute("deleted", true);
			}
		}
		return "redirect:" + showPost.getPostLinkForRedirect();
	}

	@PostMapping("/{id}/deprecate")
	public String deprecate(@PathVariable String id, HttpServletRequest req) {
		Post showPost = pc.read(id);
		Profile authUser = utils.getAuthUser(req);
		if (!utils.canEditParentPost(authUser, showPost)) {
			return "redirect:" + req.getRequestURI();
		}
		if (utils.canEdit(showPost, authUser)) {
			showPost.setDeprecated(!showPost.getDeprecated());
			showPost.update();
			utils.triggerHookEvent("question.deprecate", showPost, req);
		}
		return "redirect:" + showPost.getPostLinkForRedirect();
	}

	@PostMapping("/{id}/merge-into")
	public String merge(@PathVariable String id, @RequestParam String id2, HttpServletRequest req) {
		Post showPost = pc.read(id);
		Post targetPost = pc.read(id2);
		Profile authUser = utils.getAuthUser(req);
		if (!utils.canEditParentPost(authUser, showPost) || !utils.canEditParentPost(authUser, targetPost) ||
				showPost.isReply() || targetPost.isReply() || showPost.equals(targetPost)) {
			return "redirect:" + req.getRequestURI();
		}
		if (utils.canEdit(showPost, authUser) && utils.canEdit(targetPost, authUser)) {
			if (CONF.mergeQuestionBodies()) {
				targetPost.setBody(targetPost.getBody() + "\n\n" + showPost.getBody());
			}
			targetPost.setAnswercount(targetPost.getAnswercount() + showPost.getAnswercount());
			targetPost.setViewcount(targetPost.getViewcount() + showPost.getViewcount());
			if (showPost.hasFollowers()) {
				for (Map.Entry<String, String> entry : showPost.getFollowers().entrySet()) {
					User u = new User(entry.getKey());
					u.setEmail(entry.getValue());
					targetPost.addFollower(u);
				}
			}
			pc.readEverything(pager -> {
				List<Reply> answers = pc.getChildren(showPost, Utils.type(Reply.class), pager);
				for (Reply answer : answers) {
					answer.setParentid(targetPost.getId());
					answer.setTitle(targetPost.getTitle());
				}
				pc.createAll(answers); // overwrite
				return answers;
			});
			targetPost.update();
			showPost.delete();
			utils.deleteReportsAfterModAction(showPost);
			utils.triggerHookEvent("question.merge", targetPost, req);
		}
		return "redirect:" + targetPost.getPostLinkForRedirect();
	}

	@GetMapping(path = "/find/{q}", produces = MediaType.APPLICATION_JSON_VALUE)
	public ResponseEntity<List<Post>> findAjax(@PathVariable String q, HttpServletRequest req, HttpServletResponse res) {
		if (!utils.isDefaultSpacePublic() && !utils.isAuthenticated(req)) {
			res.setStatus(401);
			return ResponseEntity.status(401).body(Collections.emptyList());
		}
		Pager pager = new Pager(1, "votes", true, 10);
		return ResponseEntity.ok(SearchUtils.getInstance().
				fullQuestionsSearch(SearchUtils.getInstance().sanitizeQueryString(q + "*", req), pager));
	}

	private void changeSpaceForAllAnswers(Post showPost, String space) {
		if (showPost == null || showPost.isReply()) {
			return;
		}
		pc.readEverything(pager -> {
			List<Reply> answerslist = List.of();
			try {
				answerslist = pc.getChildren(showPost, Utils.type(Reply.class), pager);
				for (Reply reply : answerslist) {
					reply.setSpace(space);
				}
				if (!answerslist.isEmpty()) {
					pc.updateAll(answerslist);
					Thread.sleep(500);
				}
			} catch (InterruptedException ex) {
				logger.error(null, ex);
				Thread.currentThread().interrupt();
			}
			return answerslist;
		});
	}

	public List<Reply> getAllAnswers(Profile authUser, Post showPost, Pager itemcount, HttpServletRequest req) {
		if (showPost == null || showPost.isReply()) {
			return Collections.emptyList();
		}
		Map<String, Reply> answers = new LinkedHashMap<>();
		Pager p = new Pager(itemcount.getPage(), itemcount.getLimit());
		if (utils.postsNeedApproval(req) && (utils.isMine(showPost, authUser) || utils.isMod(authUser))) {
			for (Reply answer : showPost.getUnapprovedAnswers(p)) {
				answers.putIfAbsent(answer.getId(), answer);
			}
		}
		for (Reply answer : showPost.getAnswers(itemcount)) {
			answers.putIfAbsent(answer.getId(), answer);
		}
		itemcount.setCount(itemcount.getCount() + p.getCount());
		if (utils.postsNeedApproval(req) && authUser != null && !utils.isMod(authUser)) {
			List<UnapprovedReply> uanswerslist = pc.findQuery(Utils.type(UnapprovedReply.class),
					Config._PARENTID + ":\"" + showPost.getId() + "\" AND " +
					Config._CREATORID + ":\"" + authUser.getId() + "\"");
			itemcount.setCount(itemcount.getCount() + uanswerslist.size());
			for (Reply answer : uanswerslist) {
				answers.putIfAbsent(answer.getId(), answer);
			}
		}
		return new ArrayList<>(answers.values());
	}

	private void updatePost(Post showPost, Profile authUser, HttpServletRequest req) {
		boolean isSpam = AntiSpamUtils.isSpam(showPost, authUser, req);
		if (isSpam) {
			if (CONF.automaticSpamProtectionEnabled()) {
				return;
			} else {
				Report rep = new Report();
				rep.setName(showPost.getTitle());
				rep.setContent(Utils.abbreviate(Utils.markdownToHtml(showPost.getBody()), 2000));
				rep.setParentid(showPost.getId());
				rep.setCreatorid(authUser.getId());
				rep.setDescription("SPAM detected");
				rep.setSubType(Report.ReportType.SPAM);
				rep.setLink(showPost.getPostLink(false, false));
				rep.setAuthorName(authUser.getName());
				rep.addProperty(utils.getLang(req).get("spaces.title"), utils.getSpaceName(showPost.getSpace()));
				Report.create(rep, req);
			}
		}
		showPost.setLasteditby(authUser.getId());
		showPost.setLastedited(System.currentTimeMillis());
		if (showPost.isQuestion()) {
			showPost.setLastactivity(System.currentTimeMillis());
			showPost.update();
		} else if (showPost.isReply()) {
			Post questionPost = pc.read(showPost.getParentid());
			if (questionPost != null) {
				showPost.setSpace(questionPost.getSpace());
				questionPost.setLastactivity(System.currentTimeMillis());
				pc.updateAll(Arrays.asList(showPost, questionPost));
			} else {
				// create revision here
				showPost.update();
			}
		}
	}

	private void updateLocation(Post showPost, Post beforeUpdate, Profile authUser, String location, String latlng) {
		if (showPost.hasUpdatedLocation(beforeUpdate) && !showPost.isReply()) {
			Address addr = new Address(showPost.getId() + Para.getConfig().separator() + Utils.type(Address.class));
			if (!StringUtils.isBlank(latlng) && latlng.matches("(-?\\d+(\\.\\d+)?),\\s*(-?\\d+(\\.\\d+)?)")) {
				addr.setAddress(location);
				addr.setCountry(location);
				addr.setLatlng(latlng);
				addr.setParentid(showPost.getId());
				addr.setCreatorid(authUser.getId());
				pc.create(addr);
			} else if (StringUtils.isBlank(location) && StringUtils.isBlank(latlng)) {
				pc.delete(addr);
			}
		}
	}

	private Set<String> updateTags(Post showPost, String tags) {
		if (!StringUtils.isBlank(tags)) {
			List<String> newTags = Arrays.asList(StringUtils.split(tags, ",")).stream().
					filter(t -> ScooldUtils.isSafeTag(StringUtils.trimToEmpty(t))).toList();
			HashSet<String> addedTags = new HashSet<>(newTags);
			addedTags.removeAll(new HashSet<>(Optional.ofNullable(showPost.getTags()).orElse(Collections.emptyList())));
			if (newTags.size() >= CONF.minTagsPerPost()) {
				showPost.updateTags(showPost.getTags(), newTags);
			}
			return addedTags;
		}
		return Collections.emptySet();
	}

	private void updateSpaces(Post showPost, Profile authUser, String space, HttpServletRequest req) {
		String validSpace = utils.getValidSpaceIdExcludingAll(authUser,
				Optional.ofNullable(space).orElse(showPost.getSpace()), req);
		if (utils.canAccessSpace(authUser, validSpace) && validSpace != null
				&& !utils.getSpaceId(validSpace).equals(utils.getSpaceId(showPost.getSpace()))) {
			showPost.setSpace(validSpace);
			changeSpaceForAllAnswers(showPost, validSpace);
		}
	}

	private Map<String, Object> getNewAnswerPayload(Reply answer, HttpServletRequest req) {
		Map<String, Object> payload = new LinkedHashMap<>(ParaObjectUtils.getAnnotatedFields(answer, false));
		payload.put("author", answer == null ? null : answer.getAuthor());
		utils.triggerHookEvent("answer.create", payload, req);
		return payload;
	}

	private Object getAcceptedAnswerPayload(Post showPost, Reply answer, Profile authUser, Profile author) {
		Map<String, Object> payload = new LinkedHashMap<>(ParaObjectUtils.getAnnotatedFields(showPost, false));
		Map<String, Object> answerPayload = new LinkedHashMap<>(ParaObjectUtils.getAnnotatedFields(answer, false));
		answerPayload.put("author", author);
		payload.put("children", answerPayload);
		payload.put("authUser", authUser);
		return payload;
	}

	private void followPost(Post showPost, Profile authUser, Boolean emailme) {
		if (emailme) {
			showPost.addFollower(authUser.getUser());
		} else {
			showPost.removeFollower(authUser.getUser());
		}
		pc.update(showPost); // update without adding revisions
	}

	private String getPostLink(Post showPost) {
		return showPost.getPostLink(false, false) + (showPost.isQuestion() ? "" :  "#post-" + showPost.getId());
	}

	private void unApproveAnswer(Profile authUser, Profile author, Post showPost) {
		if (showPost != null) {
			showPost.setAnswerid("");
			showPost.setApprovalTimestamp(0L);
		}
		if (author != null && !author.equals(authUser)) {
			author.removeRep(CONF.answerApprovedRewardAuthor());
			authUser.removeRep(CONF.answerApprovedRewardVoter());
			pc.updateAll(Arrays.asList(author, authUser));
		}
	}

	private void triggerQuestionViewEvent(Post question, HttpServletRequest req) {
		if (req != null) {
			Profile authUser = utils.getAuthUser(req);
			Map<String, Object> payload = new LinkedHashMap<>(ParaObjectUtils.getAnnotatedFields(authUser, false));
			if (authUser != null) {
				payload.put("visitor", ParaObjectUtils.getAnnotatedFields(authUser, false));
			} else {
				payload.put("visitor", Collections.emptyMap());
			}
			Map<String, String> headers = new HashMap<>();
			headers.put(HttpHeaders.REFERER, req.getHeader(HttpHeaders.REFERER));
			headers.put(HttpHeaders.USER_AGENT, req.getHeader(HttpHeaders.USER_AGENT));
			headers.put("User-IP", req.getRemoteAddr());
			payload.put("headers", headers);
			payload.put("question", question);
			utils.triggerHookEvent("question.view", payload, req);
		}
	}

	private void addRepOnReplyOnce(Post parentPost, Profile author, boolean isModAction) {
		if ((!CONF.postsNeedApproval() || isModAction) && CONF.answerCreatedRewardAuthor() > 0 &&
				!parentPost.getCreatorid().equals(author.getId()) && pc.getCount(Utils.type(Reply.class),
						Map.of(Config._PARENTID, parentPost.getId(), Config._CREATORID, author.getId())) == 0) {
			author.addRep(CONF.answerCreatedRewardAuthor());
			pc.update(author);
		}
	}

	private Reply handleSpam(Reply a, Profile authUser, Map<String, String> error, HttpServletRequest req) {
		boolean isSpam = AntiSpamUtils.isSpam(a, authUser, req);
		if (isSpam && CONF.automaticSpamProtectionEnabled()) {
			error.put("body", "spam");
		} else if (isSpam && !CONF.automaticSpamProtectionEnabled()) {
			UnapprovedReply spama = new UnapprovedReply();
			spama.setTitle(a.getTitle());
			spama.setBody(a.getBody());
			spama.setTags(a.getTags());
			spama.setCreatorid(a.getCreatorid());
			spama.setParentid(a.getParentid());
			spama.setAuthor(authUser);
			spama.setSpace(a.getSpace());
			spama.setSpam(true);
			return spama;
		}
		return a;
	}

	private Map<String, String> validateReply(Reply answer, HttpServletRequest req) {
		Map<String, String> error = utils.validate(answer);
		error.remove("tags"); // blank for answers
		error.remove("title"); // blank for answers
		if (error.containsKey("body") || StringUtils.isBlank(answer.getBody())) {
			error.put("body", utils.getLang(req).get("requiredfield"));
		}
		return error;
	}
}
