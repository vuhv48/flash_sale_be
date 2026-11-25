package io.github.vuhv48.flashsale.service.impl;

import io.github.vuhv48.flashsale.common.api.ErrorStatus;
import io.github.vuhv48.flashsale.common.exception.DomainException;
import io.github.vuhv48.flashsale.event.EventStatus;
import io.github.vuhv48.flashsale.persistence.entity.EventEntity;
import io.github.vuhv48.flashsale.persistence.entity.TicketTypeEntity;
import io.github.vuhv48.flashsale.persistence.repository.EventRepository;
import io.github.vuhv48.flashsale.persistence.repository.ReservationRepository;
import io.github.vuhv48.flashsale.persistence.repository.TicketTypeRepository;
import io.github.vuhv48.flashsale.queue.CaptchaChallenge;
import io.github.vuhv48.flashsale.queue.QueueStatsView;
import io.github.vuhv48.flashsale.queue.QueueStatusView;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Service
public class QueueService {

	private final EventRepository eventRepository;
	private final ReservationRepository reservationRepository;
	private final TicketTypeRepository ticketTypeRepository;
	private final InventoryStock inventoryStock;
	private final WaitingRoom waitingRoom;
	private final CaptchaVerifier captchaVerifier;

	public QueueService(
			EventRepository eventRepository,
			ReservationRepository reservationRepository,
			TicketTypeRepository ticketTypeRepository,
			InventoryStock inventoryStock,
			WaitingRoom waitingRoom,
			CaptchaVerifier captchaVerifier
	) {
		this.eventRepository = eventRepository;
		this.reservationRepository = reservationRepository;
		this.ticketTypeRepository = ticketTypeRepository;
		this.inventoryStock = inventoryStock;
		this.waitingRoom = waitingRoom;
		this.captchaVerifier = captchaVerifier;
	}

	@Transactional(readOnly = true)
	public CaptchaChallenge captcha(UUID userId, UUID eventId, String captchaToken) {
		EventEntity event = openForQueue(eventId);
		rejectIfAtLimit(userId, event);
		rejectIfHolding(userId, event.getId());
		captchaVerifier.verify(captchaToken);
		waitingRoom.markCaptcha(eventId, userId);
		return new CaptchaChallenge(Instant.now().plus(WaitingRoom.CAPTCHA_TTL));
	}

	@Transactional(readOnly = true)
	public QueueStatusView join(UUID userId, UUID eventId) {
		EventEntity event = openForQueue(eventId);
		if (waitingRoom.inQueue(eventId, userId) || waitingRoom.admitted(eventId, userId)) {
			waitingRoom.refreshPresence(eventId, userId);
			return view(event, userId);
		}
		if (EventStatus.PAUSED.equals(event.getStatus())) {
			throw new DomainException(ErrorStatus.EVENT_STATUS_INVALID, "Sự kiện đang tạm dừng, chưa nhận lượt vào mới.");
		}
		rejectIfAtLimit(userId, event);
		rejectIfHolding(userId, eventId);
		if (!waitingRoom.hasCaptcha(eventId, userId)) {
			throw new DomainException(ErrorStatus.CAPTCHA_INVALID, ErrorStatus.CAPTCHA_INVALID.defaultMessage());
		}
		waitingRoom.join(eventId, userId, Instant.now());
		return view(event, userId);
	}

	@Transactional(readOnly = true)
	public QueueStatusView heartbeat(UUID userId, UUID eventId) {
		EventEntity event = visible(eventId);
		if (!waitingRoom.inQueue(eventId, userId)) {
			return view(event, userId);
		}
		waitingRoom.refreshPresence(eventId, userId);
		return view(event, userId);
	}

	@Transactional(readOnly = true)
	public QueueStatusView status(UUID userId, UUID eventId) {
		return view(visible(eventId), userId);
	}

	public void leave(UUID userId, UUID eventId) {
		waitingRoom.leave(eventId, userId);
	}

	@Transactional(readOnly = true)
	public QueueStatsView stats(UUID eventId) {
		EventEntity event = visible(eventId);
		int held = 0;
		int sold = 0;
		for (TicketTypeEntity ticket : ticketTypeRepository.findByEventIdAndIsDeletedFalseOrderBySortOrderAscNameAsc(eventId)) {
			held += ticket.getHeldQuantity();
			sold += ticket.getSoldQuantity();
		}
		return new QueueStatsView(
				(int) waitingRoom.waitingCount(eventId),
				(int) waitingRoom.admittedCount(eventId),
				held,
				sold,
				event.getAdmissionRate());
	}

	@Transactional
	public QueueStatsView changeRate(UUID eventId, String username, int admissionRate) {
		EventEntity event = eventRepository.findByIdAndIsDeletedFalse(eventId)
				.orElseThrow(() -> new DomainException(ErrorStatus.EVENT_NOT_FOUND, ErrorStatus.EVENT_NOT_FOUND.defaultMessage()));
		if (!EventStatus.ON_SALE.equals(event.getStatus()) && !EventStatus.APPROVED.equals(event.getStatus())) {
			throw new DomainException(ErrorStatus.EVENT_STATUS_INVALID, "Chỉ đổi tốc độ khi sự kiện sắp mở bán hoặc đang bán.");
		}
		event.setAdmissionRate(admissionRate);
		event.setUpdatedBy(username);
		return stats(eventId);
	}

	@Transactional
	public void resumeTicket(UUID eventId, UUID ticketTypeId, String username) {
		TicketTypeEntity ticket = ticketTypeRepository.findByIdAndEventIdAndIsDeletedFalse(ticketTypeId, eventId)
				.orElseThrow(() -> new DomainException(ErrorStatus.TICKET_TYPE_NOT_FOUND, ErrorStatus.TICKET_TYPE_NOT_FOUND.defaultMessage()));
		ticket.setSalePaused(false);
		ticket.setUpdatedBy(username);
		inventoryStock.publish(ticket.getId(), ticket.available());
	}

	public EventEntity requireOwned(UUID eventId, UUID organizerId) {
		EventEntity event = visible(eventId);
		if (!event.getOrganizerId().equals(organizerId)) {
			throw new DomainException(ErrorStatus.EVENT_NOT_FOUND, ErrorStatus.EVENT_NOT_FOUND.defaultMessage());
		}
		return event;
	}

	private QueueStatusView view(EventEntity event, UUID userId) {
		if (waitingRoom.admitted(event.getId(), userId)) {
			return new QueueStatusView("ADMITTED", null, null, null, waitingRoom.admissionExpiresAt(event.getId(), userId),
					"Đến lượt bạn! Bạn có 5 phút để chọn vé.");
		}
		Long rank = waitingRoom.rank(event.getId(), userId);
		if (rank == null) {
			if (!ticketTypeRepository.hasStock(event.getId())) {
				return new QueueStatusView("SOLD_OUT", null, null, null, null, "Rất tiếc, vé đã bán hết.");
			}
			return new QueueStatusView("NOT_JOINED", null, null, null, null, null);
		}
		int ahead = rank.intValue();
		int position = ahead + 1;
		int rate = Math.max(event.getAdmissionRate(), 1);
		long untilSale = 0;
		if (event.getSaleStartsAt() != null && event.getSaleStartsAt().isAfter(Instant.now())) {
			untilSale = Duration.between(Instant.now(), event.getSaleStartsAt()).toSeconds();
		}
		long eta = untilSale + (ahead / rate);
		String message = "Bạn đang ở vị trí " + position + ". Có khoảng " + ahead
				+ " người phía trước, thời gian chờ ước tính " + waitLabel(eta) + ". Đừng tải lại trang.";
		return new QueueStatusView("WAITING", position, ahead, eta, null, message);
	}

	private void rejectIfAtLimit(UUID userId, EventEntity event) {
		if (reservationRepository.countTickets(userId, event.getId()) >= event.getMaxTicketsPerUser()) {
			throw new DomainException(ErrorStatus.TICKET_LIMIT, ErrorStatus.TICKET_LIMIT.defaultMessage());
		}
	}

	private void rejectIfHolding(UUID userId, UUID eventId) {
		if (reservationRepository.existsByUserIdAndEventIdAndStatusAndIsDeletedFalse(userId, eventId, "HELD")) {
			throw new DomainException(ErrorStatus.HOLD_EXISTS, ErrorStatus.HOLD_EXISTS.defaultMessage());
		}
	}

	private EventEntity openForQueue(UUID eventId) {
		EventEntity event = visible(eventId);
		Instant now = Instant.now();
		if (event.getWaitingRoomOpensAt() == null || event.getWaitingRoomOpensAt().isAfter(now)) {
			throw new DomainException(ErrorStatus.QUEUE_CLOSED, "Phòng chờ chưa mở.");
		}
		if (event.getSaleEndsAt() != null && !event.getSaleEndsAt().isAfter(now)) {
			throw new DomainException(ErrorStatus.QUEUE_CLOSED, "Phòng chờ đã đóng.");
		}
		if (!EventStatus.APPROVED.equals(event.getStatus()) && !EventStatus.ON_SALE.equals(event.getStatus())
				&& !EventStatus.PAUSED.equals(event.getStatus())) {
			throw new DomainException(ErrorStatus.QUEUE_CLOSED, "Phòng chờ đã đóng.");
		}
		if (!ticketTypeRepository.hasStock(eventId)) {
			throw new DomainException(ErrorStatus.NOT_ENOUGH_TICKETS, "Rất tiếc, vé đã bán hết.");
		}
		return event;
	}

	private EventEntity visible(UUID eventId) {
		EventEntity event = eventRepository.findByIdAndIsDeletedFalse(eventId)
				.orElseThrow(() -> new DomainException(ErrorStatus.EVENT_NOT_FOUND, ErrorStatus.EVENT_NOT_FOUND.defaultMessage()));
		if (!EventStatus.isPublic(event.getStatus())) {
			throw new DomainException(ErrorStatus.EVENT_NOT_FOUND, ErrorStatus.EVENT_NOT_FOUND.defaultMessage());
		}
		return event;
	}

	private static String waitLabel(long seconds) {
		if (seconds < 60) {
			return Math.max(seconds, 0) + " giây";
		}
		return ((seconds + 59) / 60) + " phút";
	}
}
