package io.github.vuhv48.flashsale.queue;

import java.time.Instant;

public record CaptchaChallenge(Instant expiresAt) {
}
