package io.github.vuhv48.flashsale.service.impl;

import io.github.vuhv48.flashsale.common.api.ErrorStatus;
import io.github.vuhv48.flashsale.common.exception.DomainException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.util.Map;

@Component
public class CaptchaVerifier {

	private final String verifyUrl;
	private final String secret;
	private final RestClient client = RestClient.create();

	public CaptchaVerifier(
			@Value("${app.captcha.verify-url:}") String verifyUrl,
			@Value("${app.captcha.secret:}") String secret
	) {
		this.verifyUrl = verifyUrl;
		this.secret = secret;
	}

	public void verify(String token) {
		if (token == null || token.isBlank()) {
			throw invalid();
		}
		if (verifyUrl == null || verifyUrl.isBlank() || secret == null || secret.isBlank()) {
			throw new DomainException(ErrorStatus.CAPTCHA_INVALID, "Chưa cấu hình nhà cung cấp CAPTCHA.");
		}
		LinkedMultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		form.add("secret", secret);
		form.add("response", token);
		Map<?, ?> body;
		try {
			body = client.post()
					.uri(URI.create(verifyUrl))
					.contentType(MediaType.APPLICATION_FORM_URLENCODED)
					.body(form)
					.retrieve()
					.body(Map.class);
		} catch (RuntimeException ex) {
			throw new DomainException(ErrorStatus.CAPTCHA_INVALID, "Không xác minh được CAPTCHA.");
		}
		if (body == null || !Boolean.TRUE.equals(body.get("success"))) {
			throw invalid();
		}
	}

	private static DomainException invalid() {
		return new DomainException(ErrorStatus.CAPTCHA_INVALID, ErrorStatus.CAPTCHA_INVALID.defaultMessage());
	}
}
