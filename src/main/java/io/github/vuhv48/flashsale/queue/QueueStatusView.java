package io.github.vuhv48.flashsale.queue;

import java.time.Instant;

public record QueueStatusView(
		String state,
		Integer position,
		Integer ahead,
		Long etaSeconds,
		Instant admissionExpiresAt,
		String message
) {
}
