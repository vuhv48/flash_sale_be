package io.github.vuhv48.flashsale.service.impl;

import io.github.vuhv48.flashsale.persistence.entity.EventEntity;
import io.github.vuhv48.flashsale.persistence.repository.EventRepository;
import io.github.vuhv48.flashsale.persistence.repository.ReservationRepository;
import io.github.vuhv48.flashsale.persistence.repository.TicketTypeRepository;
import jakarta.persistence.EntityManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Slf4j
@Service
public class QueueLifecycleService {

	private final EventRepository eventRepository;
	private final ReservationRepository reservationRepository;
	private final ReservationService reservationService;
	private final TicketTypeRepository ticketTypeRepository;
	private final InventoryStock inventoryStock;
	private final WaitingRoom waitingRoom;
	private final EntityManager entityManager;
	private final TransactionTemplate transactionTemplate;

	public QueueLifecycleService(
			EventRepository eventRepository,
			ReservationRepository reservationRepository,
			ReservationService reservationService,
			TicketTypeRepository ticketTypeRepository,
			InventoryStock inventoryStock,
			WaitingRoom waitingRoom,
			EntityManager entityManager,
			PlatformTransactionManager transactionManager
	) {
		this.eventRepository = eventRepository;
		this.reservationRepository = reservationRepository;
		this.reservationService = reservationService;
		this.ticketTypeRepository = ticketTypeRepository;
		this.inventoryStock = inventoryStock;
		this.waitingRoom = waitingRoom;
		this.entityManager = entityManager;
		this.transactionTemplate = new TransactionTemplate(transactionManager);
	}

	@Scheduled(fixedRate = 1000)
	public void tick() {
		for (UUID eventId : eventRepository.findOnSaleIds()) {
			try {
				transactionTemplate.executeWithoutResult(status -> admitOrClose(eventId));
			} catch (RuntimeException ex) {
				log.warn("[queue] không cấp lượt cho {}: {}", eventId, ex.getMessage());
			}
		}
		for (UUID reservationId : reservationRepository.findExpiredIds(Instant.now())) {
			try {
				transactionTemplate.executeWithoutResult(status -> reservationService.expireOne(reservationId));
			} catch (RuntimeException ex) {
				log.warn("[queue] không hết hạn được giữ chỗ {}: {}", reservationId, ex.getMessage());
			}
		}
	}

	@Scheduled(fixedRate = 60000)
	public void reconcile() {
		Instant seedBefore = Instant.now().plus(Duration.ofMinutes(2));
		for (Object[] row : ticketTypeRepository.stocksToSeed(seedBefore)) {
			UUID ticketTypeId = (UUID) row[0];
			int dbAvailable = ((Number) row[1]).intValue();
			try {
				transactionTemplate.executeWithoutResult(status -> reconcileOne(ticketTypeId, dbAvailable));
			} catch (RuntimeException ex) {
				log.warn("[inventory] không đối soát được {}: {}", ticketTypeId, ex.getMessage());
			}
		}
	}

	private void admitOrClose(UUID eventId) {
		if (!ticketTypeRepository.hasStock(eventId)) {
			waitingRoom.clearQueue(eventId);
			return;
		}
		EventEntity event = eventRepository.findByIdAndIsDeletedFalse(eventId).orElse(null);
		if (event == null) {
			return;
		}
		waitingRoom.admit(eventId, event.getAdmissionRate());
	}

	private void reconcileOne(UUID ticketTypeId, int dbAvailable) {
		Integer redisAvailable = inventoryStock.read(ticketTypeId);
		if (redisAvailable == null || redisAvailable == dbAvailable) {
			return;
		}
		int diff = redisAvailable - dbAvailable;
		inventoryStock.publish(ticketTypeId, dbAvailable);
		entityManager.createNativeQuery("""
				UPDATE ticket_types
				SET sale_paused = true, updated_at = now(), updated_by = 'system'
				WHERE id = :id AND is_deleted = false
				""")
				.setParameter("id", ticketTypeId)
				.executeUpdate();
		entityManager.createNativeQuery("""
				INSERT INTO inventory_reconciliations (ticket_type_id, redis_available, db_available, diff, action_taken)
				VALUES (:id, :redis, :db, :diff, 'PAUSE_TYPE')
				""")
				.setParameter("id", ticketTypeId)
				.setParameter("redis", redisAvailable)
				.setParameter("db", dbAvailable)
				.setParameter("diff", diff)
				.executeUpdate();
		entityManager.createNativeQuery("""
				INSERT INTO alerts (code, severity, message, entity_type, entity_id, created_by, updated_by)
				VALUES ('INV_DIFF', 'HIGH', :message, 'TICKET_TYPE', :entityId, 'system', 'system')
				""")
				.setParameter("message", "Tồn kho Redis lệch PostgreSQL " + diff + ". Đã tạm dừng loại vé.")
				.setParameter("entityId", ticketTypeId.toString())
				.executeUpdate();
		log.warn("[inventory] loại vé {} lệch redis={} db={}, tạm dừng bán", ticketTypeId, redisAvailable, dbAvailable);
	}
}
