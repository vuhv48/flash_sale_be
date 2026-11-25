package io.github.vuhv48.flashsale.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.github.vuhv48.flashsale.persistence.entity.IntegrationOutboxEntity;
import io.github.vuhv48.flashsale.persistence.repository.IntegrationOutboxRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Component
public class SaleNotifier {

	private final IntegrationOutboxRepository outboxRepository;
	private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

	public SaleNotifier(IntegrationOutboxRepository outboxRepository) {
		this.outboxRepository = outboxRepository;
	}

	public void reservation(String type, UUID reservationId, UUID ticketTypeId, Map<String, ?> data) {
		outbox("RESERVATION", reservationId, type, ticketTypeId.toString(), data);
	}

	private void outbox(String aggregate, UUID aggregateId, String type, String key, Map<String, ?> data) {
		IntegrationOutboxEntity row = new IntegrationOutboxEntity();
		row.setAggregateType(aggregate);
		row.setAggregateId(aggregateId);
		row.setTopic(type);
		row.setMessageKey(key);
		row.setEventType(type);
		row.setPayload(json(data));
		row.setCreatedAt(Instant.now());
		outboxRepository.save(row);
	}

	private String json(Object value) {
		try {
			return objectMapper.writeValueAsString(value);
		} catch (JsonProcessingException ex) {
			throw new IllegalStateException(ex);
		}
	}
}
