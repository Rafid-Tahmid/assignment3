// Logs when a subtitle upload arrives, before the multipart audio is read.

package com.rafid.speechtotext.config;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Records arrival before the controller's multipart audio parameter is read. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SubtitleRequestLoggingFilter extends OncePerRequestFilter {
	private static final Logger log = LoggerFactory.getLogger(SubtitleRequestLoggingFilter.class);
	private static final String SUBTITLE_PATH = "/api/v1/subtitles";
	private static final String CHUNK_START_HEADER = "X-Subtitle-Start-Us";

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !"POST".equals(request.getMethod())
				|| !request.getRequestURI().equals(request.getContextPath() + SUBTITLE_PATH);
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		log.debug("Subtitle POST arrived: chunk {} us, declared body length {} bytes",
				chunkStartUs(request.getHeader(CHUNK_START_HEADER)), request.getContentLengthLong());
		chain.doFilter(request, response);
	}

	private static String chunkStartUs(String value) {
		if (value != null) {
			try {
				long startUs = Long.parseLong(value);
				if (startUs >= 0) {
					return Long.toString(startUs);
				}
			} catch (NumberFormatException ignored) {
				// The diagnostic header is optional and does not affect the request.
			}
		}
		return "unknown";
	}
}
