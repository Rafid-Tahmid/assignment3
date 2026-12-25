// Keeps token totals and audio seconds in sync across requests.

package com.rafid.speechtotext.service;

import com.rafid.speechtotext.model.GlobalStatsResponse;
import org.springframework.stereotype.Service;

@Service
public class GlobalStatsService {

	private long inputTokens;
	private long outputTokens;
	private double usageSeconds;

	/*
	 * Synchronization prevents concurrent transcription requests from losing token
	 * updates or exposing a partially updated pair of counters.
	 */
	public synchronized void recordUsage(long inputTokens, long outputTokens) {
		this.inputTokens += inputTokens;
		this.outputTokens += outputTokens;
	}

	/*
	 * Both values are read while holding the same lock, producing one consistent
	 * statistics snapshot.
	 */
	public synchronized GlobalStatsResponse getStats() {
		return new GlobalStatsResponse(inputTokens, outputTokens);
	}
	public synchronized void recordAudioUsage(double seconds) {
	    if (!Double.isFinite(seconds) || seconds < 0) {
	        throw new IllegalArgumentException(
	                "Audio duration must be finite and non-negative");
	    }

	    usageSeconds += seconds;
	}

	public synchronized double getUsageSeconds() {
	    return usageSeconds;
	}
}