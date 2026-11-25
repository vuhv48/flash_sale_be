package io.github.vuhv48.flashsale.controller;

import io.github.vuhv48.flashsale.common.api.ErrorStatus;
import io.github.vuhv48.flashsale.common.exception.DomainException;
import io.github.vuhv48.flashsale.queue.AdmissionRateRequest;
import io.github.vuhv48.flashsale.queue.QueueStatsView;
import io.github.vuhv48.flashsale.security.user.AppUserDetails;
import io.github.vuhv48.flashsale.service.impl.QueueService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@Tag(name = "Theo dõi phòng chờ", description = "Ban tổ chức và admin xem hàng chờ, admin đổi tốc độ cấp lượt")
@RestController
@RequiredArgsConstructor
public class QueueAdminController {

	private final QueueService queueService;

	@Operation(summary = "Số người trong hàng của tôi", description = "Cần READ_WAITING_ROOM.")
	@PreAuthorize("hasAuthority('READ_WAITING_ROOM')")
	@GetMapping("/api/organizer/events/{eventId}/queue")
	public QueueStatsView organizerStats(@AuthenticationPrincipal AppUserDetails user, @PathVariable UUID eventId) {
		AppUserDetails actor = require(user);
		queueService.requireOwned(eventId, actor.getId());
		return queueService.stats(eventId);
	}

	@Operation(summary = "Mở lại loại vé bị đối soát tạm dừng", description = "Cần PAUSE_SALE.")
	@PreAuthorize("hasAuthority('PAUSE_SALE')")
	@PostMapping("/api/organizer/events/{eventId}/ticket-types/{ticketTypeId}/resume-sale")
	public QueueStatsView organizerResume(
			@AuthenticationPrincipal AppUserDetails user,
			@PathVariable UUID eventId,
			@PathVariable UUID ticketTypeId
	) {
		AppUserDetails actor = require(user);
		queueService.requireOwned(eventId, actor.getId());
		queueService.resumeTicket(eventId, ticketTypeId, actor.getUsername());
		return queueService.stats(eventId);
	}

	@Operation(summary = "Số người trong hàng", description = "Cần READ_WAITING_ROOM.")
	@PreAuthorize("hasAuthority('READ_WAITING_ROOM')")
	@GetMapping("/api/admin/events/{eventId}/queue")
	public QueueStatsView adminStats(@PathVariable UUID eventId) {
		return queueService.stats(eventId);
	}

	@Operation(summary = "Đổi tốc độ cấp lượt", description = "Số người được vào mỗi giây. Cần ADJUST_ENTRY_RATE.")
	@PreAuthorize("hasAuthority('ADJUST_ENTRY_RATE')")
	@PutMapping("/api/admin/events/{eventId}/admission-rate")
	public QueueStatsView rate(
			@AuthenticationPrincipal AppUserDetails user,
			@PathVariable UUID eventId,
			@Valid @RequestBody AdmissionRateRequest request
	) {
		AppUserDetails actor = require(user);
		return queueService.changeRate(eventId, actor.getUsername(), request.admissionRate());
	}

	@Operation(summary = "Admin mở lại loại vé bị đối soát tạm dừng", description = "Cần PAUSE_SALE.")
	@PreAuthorize("hasAuthority('PAUSE_SALE')")
	@PostMapping("/api/admin/events/{eventId}/ticket-types/{ticketTypeId}/resume-sale")
	public QueueStatsView adminResume(
			@AuthenticationPrincipal AppUserDetails user,
			@PathVariable UUID eventId,
			@PathVariable UUID ticketTypeId
	) {
		queueService.resumeTicket(eventId, ticketTypeId, require(user).getUsername());
		return queueService.stats(eventId);
	}

	private static AppUserDetails require(AppUserDetails user) {
		if (user == null) {
			throw new DomainException(ErrorStatus.UNAUTHORIZED, ErrorStatus.UNAUTHORIZED.defaultMessage());
		}
		return user;
	}
}
