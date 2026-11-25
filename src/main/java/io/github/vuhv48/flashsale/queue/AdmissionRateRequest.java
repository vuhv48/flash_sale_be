package io.github.vuhv48.flashsale.queue;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record AdmissionRateRequest(
		@NotNull @Min(1) @Max(5000) Integer admissionRate
) {
}
