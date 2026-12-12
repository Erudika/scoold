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
package com.erudika.scoold.utils;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.assertEquals;
import org.junit.Test;
import org.springframework.mail.javamail.JavaMailSenderImpl;

public class ScooldEmailerTest {

	private static final String EXECUTOR_PROPERTY = "para.executor_service_enabled";
	private static final String MISSING = "missing@example.com";
	private static final String FIRST = "first@example.com";
	private static final String SECOND = "second@example.com";
	private static final String LATER = "later@example.com";

	@Test
	public void sendsToAcceptedRecipientsWithExecutorDisabled() throws Exception {
		verifyRejectedAddressDoesNotBlockDelivery(false);
	}

	@Test
	public void sendsToAcceptedRecipientsWithExecutorEnabled() throws Exception {
		verifyRejectedAddressDoesNotBlockDelivery(true);
	}

	private void verifyRejectedAddressDoesNotBlockDelivery(boolean executorEnabled) throws Exception {
		String previous = System.getProperty(EXECUTOR_PROPERTY);
		System.setProperty(EXECUTOR_PROPERTY, Boolean.toString(executorEnabled));
		InetAddress loopback = InetAddress.getLoopbackAddress();
		try (ServerSocket listener = new ServerSocket(0, 3, loopback)) {
			listener.setSoTimeout(5000);
			FutureTask<List<String>> deliveries = new FutureTask<>(() -> {
				List<String> accepted = new ArrayList<>();
				for (int i = 0; i < 3; i++) {
					try (Socket socket = listener.accept()) {
						recordDelivery(socket, accepted);
					}
				}
				// The visible To address of the BCC batch is not a user notification.
				return accepted.stream().filter(address -> !address.startsWith("noreply@")).sorted().toList();
			});
			Thread smtp = new Thread(deliveries, "test-smtp");
			smtp.setDaemon(true);
			smtp.start();

			Properties config = new Properties();
			try (InputStream input = getClass().getResourceAsStream("/application.properties")) {
				config.load(input);
			}
			JavaMailSenderImpl sender = new JavaMailSenderImpl();
			sender.setHost(loopback.getHostAddress());
			sender.setPort(listener.getLocalPort());
			sender.getJavaMailProperties().setProperty("mail.smtp.sendpartial",
					config.getProperty("spring.mail.properties.mail.smtp.sendpartial", "false"));
			sender.getJavaMailProperties().setProperty("mail.smtp.timeout", "5000");
			sender.getJavaMailProperties().setProperty("mail.smtp.connectiontimeout", "5000");

			ScooldEmailer emailer = new ScooldEmailer(sender);
			emailer.sendEmail(List.of(FIRST, MISSING, SECOND), "Mixed batch", "<p>Message</p>");
			emailer.sendEmail(List.of(MISSING), "Rejected batch", "<p>Message</p>");
			emailer.sendEmail(List.of(LATER), "Later batch", "<p>Message</p>");

			assertEquals(List.of(FIRST, LATER, SECOND), deliveries.get(10, TimeUnit.SECONDS));
		} finally {
			if (previous == null) {
				System.clearProperty(EXECUTOR_PROPERTY);
			} else {
				System.setProperty(EXECUTOR_PROPERTY, previous);
			}
		}
	}

	private void recordDelivery(Socket socket, List<String> deliveries) throws IOException {
		socket.setSoTimeout(5000);
		BufferedReader input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
		BufferedWriter output = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.US_ASCII));
		List<String> recipients = new ArrayList<>();
		reply(output, "220 test SMTP");
		String line;
		while ((line = input.readLine()) != null) {
			if (line.startsWith("RCPT TO:")) {
				String address = line.substring("RCPT TO:".length()).replace("<", "").replace(">", "").trim().
						toLowerCase(Locale.ROOT);
				if (address.equals(MISSING)) {
					reply(output, "550 5.1.1 Mailbox does not exist");
				} else {
					recipients.add(address);
					reply(output, "250 2.1.5 Recipient accepted");
				}
			} else if (line.equals("DATA")) {
				reply(output, "354 End data with <CRLF>.<CRLF>");
				while ((line = input.readLine()) != null && !line.equals(".")) {
					// Consume the message body.
				}
				if (line != null) {
					deliveries.addAll(recipients);
					reply(output, "250 2.0.0 Message accepted");
				}
			} else if (line.equals("QUIT")) {
				reply(output, "221 2.0.0 Goodbye");
				return;
			} else {
				reply(output, "250 2.0.0 OK");
			}
		}
	}

	private void reply(BufferedWriter output, String response) throws IOException {
		output.write(response + "\r\n");
		output.flush();
	}
}
