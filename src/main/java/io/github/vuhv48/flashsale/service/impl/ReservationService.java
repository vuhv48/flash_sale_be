package io.github.vuhv48.flashsale.service.impl;

import io.github.vuhv48.flashsale.common.api.ErrorStatus;
import io.github.vuhv48.flashsale.common.exception.DomainException;
import io.github.vuhv48.flashsale.event.EventStatus;
import io.github.vuhv48.flashsale.persistence.entity.EventEntity;
import io.github.vuhv48.flashsale.persistence.entity.ReservationEntity;
import io.github.vuhv48.flashsale.persistence.repository.EventRepository;
import io.github.vuhv48.flashsale.persistence.repository.ReservationRepository;
import io.github.vuhv48.flashsale.persistence.repository.TicketTypeRepository;
import io.github.vuhv48.flashsale.reservation.ReservationView;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class ReservationService {

	private static final Duration EXTENSION = Duration.ofMinutes(5);

	private final EventRepository eventRepository;
	private final TicketTypeRepository ticketTypeRepository;
	private final ReservationRepository reservationRepository;
	private final InventoryStock inventoryStock;
	private final WaitingRoom waitingRoom;
	private final SaleNotifier saleNotifier;
	private final EventCache eventCache;
	private final EntityManager entityManager;

	public ReservationService(
			EventRepository eventRepository,
			TicketTypeRepository ticketTypeRepository,
			ReservationRepository reservationRepository,
			InventoryStock inventoryStock,
			WaitingRoom waitingRoom,
			SaleNotifier saleNotifier,
			EventCache eventCache,
			EntityManager entityManager
	) {
		this.eventRepository = eventRepository;
		this.ticketTypeRepository = ticketTypeRepository;
		this.reservationRepository = reservationRepository;
		this.inventoryStock = inventoryStock;
		this.waitingRoom = waitingRoom;
		this.saleNotifier = saleNotifier;
		this.eventCache = eventCache;
		this.entityManager = entityManager;
	}

	@Transactional
	public ReservationView hold(UUID userId, String username, UUID eventId, UUID ticketTypeId, int quantity) {
		EventEntity event = eventRepository.findByIdAndIsDeletedFalse(eventId)
				.orElseThrow(() -> new DomainException(ErrorStatus.EVENT_NOT_FOUND, ErrorStatus.EVENT_NOT_FOUND.defaultMessage()));
		if (!EventStatus.ON_SALE.equals(event.getStatus())) {
			String message = EventStatus.PAUSED.equals(event.getStatus())
					? "Sự kiện đang tạm dừng, chưa nhận giữ chỗ mới."
					: "Sự kiện chưa mở bán.";
			throw new DomainException(ErrorStatus.EVENT_STATUS_INVALID, message);
		}
		var ticket = ticketTypeRepository.findByIdAndEventIdAndIsDeletedFalse(ticketTypeId, eventId)
				.orElseThrow(() -> new DomainException(ErrorStatus.TICKET_TYPE_NOT_FOUND, ErrorStatus.TICKET_TYPE_NOT_FOUND.defaultMessage()));
		if (ticket.isSalePaused()) {
			throw new DomainException(ErrorStatus.EVENT_STATUS_INVALID, "Loại vé này đang tạm dừng bán.");
		}
		Instant now = Instant.now();
		if (reservationRepository.existsByUserIdAndEventIdAndStatusAndIsDeletedFalse(userId, eventId, "HELD")) {
			throw new DomainException(ErrorStatus.HOLD_EXISTS, ErrorStatus.HOLD_EXISTS.defaultMessage());
		}
		long owned = reservationRepository.countTickets(userId, eventId);
		int remainingAllowance = event.getMaxTicketsPerUser() - (int) owned;
		if (remainingAllowance <= 0) {
			throw new DomainException(ErrorStatus.TICKET_LIMIT, ErrorStatus.TICKET_LIMIT.defaultMessage());
		}
		if (quantity > remainingAllowance) {
			throw new DomainException(ErrorStatus.TICKET_LIMIT, "Bạn chỉ còn được mua thêm " + remainingAllowance + " vé cho sự kiện này.");
		}
		long admissionTtl = waitingRoom.takeAdmission(eventId, userId);
		if (admissionTtl < 0) {
			throw new DomainException(ErrorStatus.ADMISSION_REQUIRED, ErrorStatus.ADMISSION_REQUIRED.defaultMessage());
		}

		InventoryStock.Take take = inventoryStock.take(ticketTypeId, quantity);
		if (take == InventoryStock.Take.SHORT) {
			waitingRoom.restoreAdmission(eventId, userId, admissionTtl);
			throw notEnough(available(ticketTypeId));
		}
		boolean refundRedis = take == InventoryStock.Take.ENOUGH;
		try {
			int updated = increaseHeld(ticketTypeId, quantity);
			if (updated == 0) {
				if (refundRedis) {
					inventoryStock.giveBack(ticketTypeId, quantity);
				}
				refundRedis = false;
				throw notEnough(available(ticketTypeId));
			}
			ReservationEntity reservation = new ReservationEntity();
			reservation.setUserId(userId);
			reservation.setEventId(eventId);
			reservation.setTicketTypeId(ticketTypeId);
			reservation.setQuantity(quantity);
			reservation.setStatus("HELD");
			reservation.setExpiresAt(now.plus(Duration.ofMinutes(event.getHoldMinutes())));
			reservation.setCreatedBy(username);
			reservation.setUpdatedBy(username);
			reservationRepository.save(reservation);
			int left = available(ticketTypeId);
			if (take == InventoryStock.Take.MISSING) {
				inventoryStock.publish(ticketTypeId, left);
			}
			saleNotifier.reservation("reservation.created", reservation.getId(), ticketTypeId, Map.of(
					"eventId", eventId.toString(),
					"userId", userId.toString(),
					"quantity", quantity));
			eventCache.evict(eventId);
			String message = "Đã giữ " + quantity + " vé. Hoàn tất thanh toán trong " + event.getHoldMinutes() + ":00.";
			return toView(reservation, ticket.getName(), ticket.getPrice(), message);
		} catch (RuntimeException ex) {
			waitingRoom.restoreAdmission(eventId, userId, admissionTtl);
			if (refundRedis) {
				inventoryStock.giveBack(ticketTypeId, quantity);
			}
			throw ex;
		}
	}

	@Transactional(readOnly = true)
	public ReservationView get(UUID userId, UUID reservationId) {
		return toView(own(userId, reservationId), null, 0, null);
	}

	@Transactional(readOnly = true)
	public List<ReservationView> mine(UUID userId) {
		return reservationRepository.findByUserIdAndStatusAndIsDeletedFalseOrderByExpiresAtAsc(userId, "HELD").stream()
				.map(row -> toView(row, null, 0, null))
				.toList();
	}

	@Transactional
	public ReservationView cancel(UUID userId, String username, UUID reservationId) {
		ReservationEntity reservation = reservationRepository.lockById(reservationId)
				.orElseThrow(() -> new DomainException(ErrorStatus.RESERVATION_NOT_FOUND, ErrorStatus.RESERVATION_NOT_FOUND.defaultMessage()));
		if (!reservation.getUserId().equals(userId) || reservation.isDeleted()) {
			throw new DomainException(ErrorStatus.RESERVATION_NOT_FOUND, ErrorStatus.RESERVATION_NOT_FOUND.defaultMessage());
		}
		release(reservation, "CANCELLED", "USER_CANCELLED", username);
		eventCache.evict(reservation.getEventId());
		return toView(reservation, null, 0, "Đã hủy giữ chỗ. Vé đã được trả lại.");
	}

	@Transactional
	public void expireOne(UUID reservationId) {
		ReservationEntity reservation = reservationRepository.lockById(reservationId).orElse(null);
		if (reservation == null || reservation.isDeleted() || !"HELD".equals(reservation.getStatus())) {
			return;
		}
		if (reservation.getExpiresAt().isAfter(Instant.now())) {
			return;
		}
		if (!reservation.isExtended() && reservationRepository.countPendingPayment(reservation.getId()) > 0) {
			reservation.setExtended(true);
			reservation.setExpiresAt(reservation.getExpiresAt().plus(EXTENSION));
			reservation.setUpdatedBy("system");
			return;
		}
		release(reservation, "EXPIRED", "EXPIRED", "system");
		saleNotifier.reservation("reservation.expired", reservation.getId(), reservation.getTicketTypeId(), Map.of(
				"eventId", reservation.getEventId().toString(),
				"quantity", reservation.getQuantity()));
		eventCache.evict(reservation.getEventId());
	}

	private void release(ReservationEntity reservation, String status, String reason, String actor) {
		int updated = entityManager.createNativeQuery("""
				UPDATE ticket_types
				SET held_quantity = held_quantity - :qty, updated_at = now(), updated_by = :actor
				WHERE id = :id AND held_quantity >= :qty
				""")
				.setParameter("qty", reservation.getQuantity())
				.setParameter("id", reservation.getTicketTypeId())
				.setParameter("actor", actor)
				.executeUpdate();
		if (updated == 0) {
			throw new DomainException(ErrorStatus.ILLEGAL_STATE, "Không trả được vé về kho.");
		}
		reservation.setStatus(status);
		reservation.setReleasedAt(Instant.now());
		reservation.setReleaseReason(reason);
		reservation.setUpdatedBy(actor);
		inventoryStock.publish(reservation.getTicketTypeId(), available(reservation.getTicketTypeId()));
		if ("CANCELLED".equals(status)) {
			saleNotifier.reservation("reservation.cancelled", reservation.getId(), reservation.getTicketTypeId(), Map.of(
					"eventId", reservation.getEventId().toString(),
					"quantity", reservation.getQuantity(),
					"reason", reason));
		}
	}

	private ReservationEntity own(UUID userId, UUID reservationId) {
		return reservationRepository.findByIdAndUserIdAndIsDeletedFalse(reservationId, userId)
				.orElseThrow(() -> new DomainException(ErrorStatus.RESERVATION_NOT_FOUND, ErrorStatus.RESERVATION_NOT_FOUND.defaultMessage()));
	}

	private int increaseHeld(UUID ticketTypeId, int quantity) {
		return entityManager.createNativeQuery("""
				UPDATE ticket_types
				SET held_quantity = held_quantity + :qty, updated_at = now()
				WHERE id = :id AND is_deleted = false AND sale_paused = false
				  AND held_quantity + sold_quantity + :qty <= total_quantity
				""")
				.setParameter("qty", quantity)
				.setParameter("id", ticketTypeId)
				.executeUpdate();
	}

	private int available(UUID ticketTypeId) {
		Number value = (Number) entityManager.createNativeQuery("""
				SELECT total_quantity - held_quantity - sold_quantity FROM ticket_types WHERE id = :id
				""")
				.setParameter("id", ticketTypeId)
				.getSingleResult();
		return value.intValue();
	}

	private ReservationView toView(ReservationEntity reservation, String ticketName, long unitPrice, String message) {
		if (ticketName == null) {
			var ticket = ticketTypeRepository.findById(reservation.getTicketTypeId()).orElse(null);
			if (ticket != null) {
				ticketName = ticket.getName();
				unitPrice = ticket.getPrice();
			}
		}
		long seconds = Math.max(0, Duration.between(Instant.now(), reservation.getExpiresAt()).toSeconds());
		if (!"HELD".equals(reservation.getStatus())) {
			seconds = 0;
		}
		return new ReservationView(
				reservation.getId(),
				reservation.getEventId(),
				reservation.getTicketTypeId(),
				ticketName,
				reservation.getQuantity(),
				unitPrice,
				reservation.getStatus(),
				reservation.getExpiresAt(),
				seconds,
				reservation.isExtended(),
				message);
	}

	private static DomainException notEnough(int left) {
		if (left <= 0) {
			return new DomainException(ErrorStatus.NOT_ENOUGH_TICKETS, "Đã hết vé.");
		}
		return new DomainException(ErrorStatus.NOT_ENOUGH_TICKETS, "Loại vé này chỉ còn " + left + " vé.");
	}

}
