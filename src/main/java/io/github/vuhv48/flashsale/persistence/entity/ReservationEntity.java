package io.github.vuhv48.flashsale.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Entity
@Table(name = "reservations")
public class ReservationEntity extends BaseAuditableEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(name = "user_id", nullable = false)
	private UUID userId;

	@Column(name = "event_id", nullable = false)
	private UUID eventId;

	@Column(name = "ticket_type_id", nullable = false)
	private UUID ticketTypeId;

	@Column(nullable = false)
	private int quantity;

	@Column(nullable = false, length = 20)
	private String status;

	@Column(name = "expires_at", nullable = false)
	private Instant expiresAt;

	@Column(nullable = false)
	private boolean extended;

	@Column(name = "confirmed_at")
	private Instant confirmedAt;

	@Column(name = "released_at")
	private Instant releasedAt;

	@Column(name = "release_reason", length = 30)
	private String releaseReason;
}
