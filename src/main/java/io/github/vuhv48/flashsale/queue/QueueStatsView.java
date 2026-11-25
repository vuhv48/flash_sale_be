package io.github.vuhv48.flashsale.queue;

public record QueueStatsView(
		long waiting,
		long admitted,
		int heldQuantity,
		int soldQuantity,
		int admissionRate
) {
}
