package io.github.vuhv48.flashsale.reservation;

import java.time.Instant;
import java.util.UUID;

public record ReservationView(
		UUID id,
		UUID eventId,
		UUID ticketTypeId,
		String ticketName,
		int quantity,
		long unitPrice,
		String status,
		Instant expiresAt,
		long secondsLeft,
		boolean extended,
		String message
) {
}
