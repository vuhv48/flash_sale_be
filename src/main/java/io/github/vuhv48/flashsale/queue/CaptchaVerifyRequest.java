package io.github.vuhv48.flashsale.queue;

import jakarta.validation.constraints.NotBlank;

public record CaptchaVerifyRequest(@NotBlank String captchaToken) {
}
