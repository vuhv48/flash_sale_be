package io.github.vuhv48.flashsale.controller;

import io.github.vuhv48.flashsale.common.api.ErrorStatus;
import io.github.vuhv48.flashsale.common.exception.DomainException;
import io.github.vuhv48.flashsale.queue.CaptchaChallenge;
import io.github.vuhv48.flashsale.queue.CaptchaVerifyRequest;
import io.github.vuhv48.flashsale.queue.QueueStatusView;
import io.github.vuhv48.flashsale.security.user.AppUserDetails;
import io.github.vuhv48.flashsale.service.impl.QueueService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@Tag(name = "Phòng chờ", description = "Khách vào hàng chờ và xem vị trí")
@RestController
@RequestMapping("/api/events/{eventId}/queue")
@RequiredArgsConstructor
public class QueueController {

	private final QueueService queueService;

	@Operation(summary = "Xác minh CAPTCHA", description = "Gửi token của nhà cung cấp. Thành công thì được vào hàng trong 5 phút. Cần ENTER_WAITING_ROOM.")
	@PreAuthorize("hasAuthority('ENTER_WAITING_ROOM')")
	@PostMapping("/captcha")
	public CaptchaChallenge captcha(
			@AuthenticationPrincipal AppUserDetails user,
			@PathVariable UUID eventId,
			@Valid @RequestBody CaptchaVerifyRequest request
	) {
		return queueService.captcha(require(user).getId(), eventId, request.captchaToken());
	}

	@Operation(summary = "Vào hàng chờ", description = "Mỗi tài khoản một vị trí. Đã có trong hàng thì giữ vị trí cũ. Cần ENTER_WAITING_ROOM.")
	@PreAuthorize("hasAuthority('ENTER_WAITING_ROOM')")
	@PostMapping
	public QueueStatusView join(@AuthenticationPrincipal AppUserDetails user, @PathVariable UUID eventId) {
		return queueService.join(require(user).getId(), eventId);
	}

	@Operation(summary = "Giữ chỗ trong hàng", description = "Làm mới hiện diện, hết hạn sau 120 giây. Cần ENTER_WAITING_ROOM.")
	@PreAuthorize("hasAuthority('ENTER_WAITING_ROOM')")
	@PostMapping("/heartbeat")
	public QueueStatusView heartbeat(@AuthenticationPrincipal AppUserDetails user, @PathVariable UUID eventId) {
		return queueService.heartbeat(require(user).getId(), eventId);
	}

	@Operation(summary = "Vị trí trong hàng", description = "Cần ENTER_WAITING_ROOM.")
	@PreAuthorize("hasAuthority('ENTER_WAITING_ROOM')")
	@GetMapping
	public QueueStatusView status(@AuthenticationPrincipal AppUserDetails user, @PathVariable UUID eventId) {
		return queueService.status(require(user).getId(), eventId);
	}

	@Operation(summary = "Rời hàng chờ", description = "Cần ENTER_WAITING_ROOM.")
	@PreAuthorize("hasAuthority('ENTER_WAITING_ROOM')")
	@DeleteMapping
	public void leave(@AuthenticationPrincipal AppUserDetails user, @PathVariable UUID eventId) {
		queueService.leave(require(user).getId(), eventId);
	}

	private static AppUserDetails require(AppUserDetails user) {
		if (user == null) {
			throw new DomainException(ErrorStatus.UNAUTHORIZED, ErrorStatus.UNAUTHORIZED.defaultMessage());
		}
		return user;
	}
}
