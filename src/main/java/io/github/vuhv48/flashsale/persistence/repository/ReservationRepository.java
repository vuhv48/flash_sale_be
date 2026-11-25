package io.github.vuhv48.flashsale.persistence.repository;

import io.github.vuhv48.flashsale.persistence.entity.ReservationEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ReservationRepository extends JpaRepository<ReservationEntity, UUID> {

	Optional<ReservationEntity> findByIdAndUserIdAndIsDeletedFalse(UUID id, UUID userId);

	boolean existsByUserIdAndEventIdAndStatusAndIsDeletedFalse(UUID userId, UUID eventId, String status);

	List<ReservationEntity> findByUserIdAndStatusAndIsDeletedFalseOrderByExpiresAtAsc(UUID userId, String status);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select r from ReservationEntity r where r.id = :id")
	Optional<ReservationEntity> lockById(@Param("id") UUID id);

	@Query("""
			select coalesce(sum(r.quantity), 0) from ReservationEntity r
			where r.userId = :userId and r.eventId = :eventId and r.isDeleted = false
			  and r.status in ('HELD', 'CONFIRMED')
			""")
	long countTickets(@Param("userId") UUID userId, @Param("eventId") UUID eventId);

	@Query("""
			select r.id from ReservationEntity r
			where r.status = 'HELD' and r.isDeleted = false and r.expiresAt <= :now
			""")
	List<UUID> findExpiredIds(@Param("now") Instant now);

	@Query(value = """
			select count(*) from orders
			where reservation_id = :id and status = 'PENDING_PAYMENT' and is_deleted = false
			""", nativeQuery = true)
	long countPendingPayment(@Param("id") UUID id);
}
