package io.github.vuhv48.flashsale.controller;

import io.github.vuhv48.flashsale.common.api.ErrorStatus;
import io.github.vuhv48.flashsale.common.exception.DomainException;
import io.github.vuhv48.flashsale.reservation.HoldTicketRequest;
import io.github.vuhv48.flashsale.reservation.ReservationView;
import io.github.vuhv48.flashsale.security.user.AppUserDetails;
import io.github.vuhv48.flashsale.service.impl.ReservationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@Tag(name = "Giữ chỗ", description = "Khách có lượt vào giữ vé trước khi thanh toán")
@RestController
@RequiredArgsConstructor
public class ReservationController {

	private final ReservationService reservationService;

	@Operation(summary = "Giữ vé", description = "Cần lượt vào còn hạn và sự kiện đang bán. Trừ tồn kho trong một lần cập nhật. Cần HOLD_TICKET.")
	@PreAuthorize("hasAuthority('HOLD_TICKET')")
	@PostMapping("/api/events/{eventId}/reservations")
	@ResponseStatus(HttpStatus.CREATED)
	public ReservationView hold(
			@AuthenticationPrincipal AppUserDetails user,
			@PathVariable UUID eventId,
			@Valid @RequestBody HoldTicketRequest request
	) {
		AppUserDetails actor = require(user);
		return reservationService.hold(actor.getId(), actor.getUsername(), eventId, request.ticketTypeId(), request.quantity());
	}

	@Operation(summary = "Giữ chỗ đang có của tôi", description = "Chỉ các giữ chỗ còn hạn. Cần HOLD_TICKET.")
	@PreAuthorize("hasAuthority('HOLD_TICKET')")
	@GetMapping("/api/me/reservations")
	public List<ReservationView> mine(@AuthenticationPrincipal AppUserDetails user) {
		return reservationService.mine(require(user).getId());
	}

	@Operation(summary = "Chi tiết giữ chỗ của tôi", description = "Có đồng hồ giây còn lại. Cần HOLD_TICKET.")
	@PreAuthorize("hasAuthority('HOLD_TICKET')")
	@GetMapping("/api/me/reservations/{id}")
	public ReservationView get(@AuthenticationPrincipal AppUserDetails user, @PathVariable UUID id) {
		return reservationService.get(require(user).getId(), id);
	}

	@Operation(summary = "Hủy giữ chỗ", description = "Vé trả về kho ngay. Cần CANCEL_HOLD.")
	@PreAuthorize("hasAuthority('CANCEL_HOLD')")
	@PostMapping("/api/me/reservations/{id}/cancel")
	public ReservationView cancel(@AuthenticationPrincipal AppUserDetails user, @PathVariable UUID id) {
		AppUserDetails actor = require(user);
		return reservationService.cancel(actor.getId(), actor.getUsername(), id);
	}

	private static AppUserDetails require(AppUserDetails user) {
		if (user == null) {
			throw new DomainException(ErrorStatus.UNAUTHORIZED, ErrorStatus.UNAUTHORIZED.defaultMessage());
		}
		return user;
	}
}
