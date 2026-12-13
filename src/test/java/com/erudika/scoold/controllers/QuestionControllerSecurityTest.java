/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 *
 * Licensed under the Apache License, Version 2.0.
 */
package com.erudika.scoold.controllers;

import com.erudika.para.client.ParaClient;
import static com.erudika.scoold.ScooldServer.REST_ENTITY_ATTRIBUTE;
import com.erudika.scoold.api.ApiController;
import com.erudika.scoold.core.Profile;
import com.erudika.scoold.core.Question;
import com.erudika.scoold.core.Reply;
import com.erudika.scoold.core.Revision;
import com.erudika.scoold.utils.DashboardService;
import com.erudika.scoold.utils.ScooldUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Collections;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.ui.Model;

public class QuestionControllerSecurityTest {
	private ParaClient pc;
	private ScooldUtils utils;
	private HttpServletRequest req;
	private HttpServletResponse res;
	private Profile user;
	private QuestionController controller;
	private Question question;

	@Before
	public void setUp() {
		pc = mock(ParaClient.class);
		utils = mock(ScooldUtils.class);
		req = mock(HttpServletRequest.class);
		res = mock(HttpServletResponse.class);
		user = new Profile();
		user.setId("profile:user");
		question = spy(new Question());
		question.setId("question:private");
		question.setRevisionid("revision:existing");
		doReturn("space:private").when(question).getSpace();
		doNothing().when(question).update();
		when(pc.read("question:private")).thenReturn(question);
		when(utils.getParaClient()).thenReturn(pc);
		doCallRealMethod().when(utils).canAccessParentPost(any(), any());
		doCallRealMethod().when(utils).canEditParentPost(any(), any());
		when(utils.getAuthUser(req)).thenReturn(user);
		when(utils.canEdit(question, user)).thenReturn(true);
		when(req.getRequestURI()).thenReturn("/question/question:private/edit");
		controller = new QuestionController(utils, mock(DashboardService.class));
	}

	@Test
	public void inaccessibleQuestionIsNotEditedOrReturned() {
		Model model = new ExtendedModelMap();
		controller.edit("question:private", "changed", "secret replacement", "", null, null,
				"space:allowed", req, res, model);
		assertNull(model.getAttribute("post"));
		assertNotEquals("secret replacement", question.getBody());
	}

	@Test
	public void unrelatedAnswerCannotBeAccepted() {
		Reply answer = new Reply();
		answer.setId("reply:other");
		answer.setParentid("question:other");
		answer.setCreatorid("profile:author");
		when(pc.read("reply:other")).thenReturn(answer);
		when(pc.read("profile:author")).thenReturn(new Profile());
		when(utils.canAccessSpace(user, "space:private")).thenReturn(true);
		when(utils.canApproveReply(question, user)).thenReturn(true);
		when(utils.isAuthenticated(req)).thenReturn(true);
		controller.approve("question:private", "reply:other", req);
		assertNotEquals("reply:other", question.getAnswerid());
	}

	@Test
	public void inaccessibleApiEditDoesNotReturnPrivatePost() {
		when(req.getAttribute(REST_ENTITY_ATTRIBUTE)).thenReturn(Map.of(
				"space", "space:allowed", "tags", Collections.emptyList(), "body", "changed"));
		when(utils.getSpaceId("space:allowed")).thenReturn("space:allowed");
		when(pc.readAll(anyList())).thenReturn(Collections.emptyList());
		ApiController api = new ApiController(utils, pc, null, controller, null, null, null,
				null, null, null, null, null, null);
		assertNull(api.updatePost("question:private", req, res));
		verify(res).setStatus(404);
	}

	@Test
	public void inaccessibleActionsDoNotChangeQuestion() {
		when(utils.isMod(user)).thenReturn(true);
		controller.close("question:private", req);
		controller.deprecate("question:private", req);
		controller.delete("question:private", req, new ExtendedModelMap());
		controller.restore("question:private", "revision:private", req);
		controller.approve("question:private", "reply:private", req);
		controller.modApprove("question:private", req);
		assertFalse(question.isClosed());
		assertFalse(question.getDeprecated());
		verify(question, never()).update();
		verify(question, never()).delete();
		verify(pc, never()).create(any());
	}

	@Test
	public void mergeRejectsEitherInaccessibleQuestion() {
		Question other = spy(new Question());
		other.setId("question:allowed");
		doReturn("space:allowed").when(other).getSpace();
		when(pc.read("question:allowed")).thenReturn(other);
		when(utils.canEdit(other, user)).thenReturn(true);
		when(utils.canAccessSpace(user, "space:allowed")).thenReturn(true);
		controller.merge("question:private", "question:allowed", req);
		controller.merge("question:allowed", "question:private", req);
		verify(question, never()).delete();
		verify(other, never()).delete();
		verify(pc, never()).createAll(anyList());
	}

	@Test
	public void replyAccessUsesParentSpaceAndRejectsMissingParent() {
		Reply reply = spy(new Reply());
		reply.setId("reply:private");
		reply.setParentid("question:private");
		doReturn("space:allowed").when(reply).getSpace();
		when(pc.read("reply:private")).thenReturn(reply);
		when(utils.canEdit(reply, user)).thenReturn(true);
		when(utils.canAccessSpace(user, "space:allowed")).thenReturn(true);
		controller.deprecate("reply:private", req);
		when(pc.read("question:private")).thenReturn(null);
		controller.deprecate("reply:private", req);
		verify(reply, never()).update();
	}

	@Test
	public void accessibleQuestionCanBeDeprecated() {
		when(utils.canAccessSpace(user, "space:private")).thenReturn(true);
		controller.deprecate("question:private", req);
		assertTrue(question.getDeprecated());
		verify(question).update();
	}

	@Test
	public void moderatorCannotConvertUnrelatedAnswer() {
		Reply answer = new Reply();
		answer.setId("reply:other");
		answer.setParentid("question:other");
		when(pc.read("reply:other")).thenReturn(answer);
		when(utils.canAccessSpace(user, "space:private")).thenReturn(true);
		when(utils.isMod(user)).thenReturn(true);
		controller.makeComment("question:private", "reply:other", req);
		verify(pc, never()).create(any());
	}

	@Test
	public void revisionMustBelongToPost() {
		Revision revision = new Revision("revision:other");
		revision.setParentid("question:other");
		revision.setBody("private content");
		when(pc.read("revision:other")).thenReturn(revision);
		try (MockedStatic<ScooldUtils> singleton = mockStatic(ScooldUtils.class)) {
			singleton.when(ScooldUtils::getInstance).thenReturn(utils);
			assertFalse(question.restoreRevision("revision:other", req));
			assertNotEquals("private content", question.getBody());
			verify(pc, never()).update(question);
		}
	}

	@Test
	public void revisionForSamePostCanBeRestored() {
		Revision revision = new Revision("revision:own");
		revision.setParentid(question.getId());
		revision.setBody("restored content");
		when(pc.read("revision:own")).thenReturn(revision);
		try (MockedStatic<ScooldUtils> singleton = mockStatic(ScooldUtils.class)) {
			singleton.when(ScooldUtils::getInstance).thenReturn(utils);
			assertTrue(question.restoreRevision("revision:own", req));
			assertEquals("restored content", question.getBody());
			verify(pc).update(question);
		}
	}
}
