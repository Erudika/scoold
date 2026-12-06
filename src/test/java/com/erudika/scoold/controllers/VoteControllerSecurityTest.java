/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.erudika.scoold.controllers;

import com.erudika.para.client.ParaClient;
import com.erudika.para.core.Sysprop;
import com.erudika.scoold.core.Comment;
import com.erudika.scoold.core.Profile;
import com.erudika.scoold.core.Question;
import com.erudika.scoold.core.Reply;
import com.erudika.scoold.utils.ScooldUtils;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class VoteControllerSecurityTest {

	private ParaClient pc;
	private ScooldUtils utils;
	private HttpServletRequest req;
	private Profile user;
	private VoteController controller;

	@Before
	public void setUp() {
		pc = mock(ParaClient.class);
		utils = mock(ScooldUtils.class);
		req = mock(HttpServletRequest.class);
		user = new Profile();
		user.setId("profile:voter");
		when(utils.getParaClient()).thenReturn(pc);
		when(utils.getAuthUser(req)).thenReturn(user);
		when(pc.readAll(anyList())).thenReturn(Collections.emptyList());
		controller = new VoteController(utils);
	}

	@Test
	public void rejectsVotesOnPostsOutsideTheUsersSpace() {
		Question question = spy(new Question());
		question.setId("question:private");
		doReturn("space:private").when(question).getSpace();
		Reply reply = spy(new Reply());
		reply.setId("reply:private");
		doReturn("space:private").when(reply).getSpace();

		assertFalse(controller.processVoteRequest(true, question, req));
		assertFalse(controller.processVoteRequest(false, reply, req));
		verify(pc, never()).readAll(anyList());
	}

	@Test
	public void rejectsVotesOnCommentsOutsideTheUsersSpace() {
		Question parent = spy(new Question());
		doReturn("space:private").when(parent).getSpace();
		Comment comment = new Comment("profile:author", "comment", "question:private");
		when(pc.read("question:private")).thenReturn(parent);

		assertFalse(controller.processVoteRequest(true, comment, req));
		assertFalse(controller.processVoteRequest(false, comment, req));
		verify(pc, never()).readAll(anyList());
	}

	@Test
	public void rejectsCommentsWithMissingOrInvalidParentsAndOtherObjects() {
		Comment missing = new Comment("profile:author", "comment", "question:missing");
		Comment invalid = new Comment("profile:author", "comment", "invalid:parent");
		when(pc.read("invalid:parent")).thenReturn(new Sysprop());

		assertFalse(controller.processVoteRequest(true, missing, req));
		assertFalse(controller.processVoteRequest(false, invalid, req));
		assertFalse(controller.processVoteRequest(true, new Sysprop(), req));
		verify(pc, never()).readAll(anyList());
	}

	@Test
	public void allowsVotesOnAccessiblePostsAndComments() {
		Question post = spy(new Question());
		post.setId("question:allowed");
		post.setCreatorid("profile:author");
		doReturn("space:allowed").when(post).getSpace();
		Comment comment = new Comment("profile:author", "comment", "question:allowed");
		comment.setId("comment:allowed");
		when(pc.read("question:allowed")).thenReturn(post);
		when(utils.canAccessSpace(user, "space:allowed")).thenReturn(true);
		when(pc.voteUp(any(), anyString(), anyInt(), anyInt())).thenReturn(true);
		when(pc.voteDown(any(), anyString(), anyInt(), anyInt())).thenReturn(true);

		assertTrue(controller.processVoteRequest(true, post, req));
		assertTrue(controller.processVoteRequest(false, comment, req));
	}
}
