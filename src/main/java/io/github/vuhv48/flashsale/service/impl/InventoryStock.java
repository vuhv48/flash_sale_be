package io.github.vuhv48.flashsale.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Slf4j
@Component
public class InventoryStock {

	public enum Take {
		ENOUGH, SHORT, MISSING
	}

	private static final DefaultRedisScript<Long> TAKE = new DefaultRedisScript<>("""
			local current = redis.call('GET', KEYS[1])
			if not current then return -2 end
			local have = tonumber(current)
			local qty = tonumber(ARGV[1])
			if have < qty then return -1 end
			return redis.call('DECRBY', KEYS[1], qty)
			""", Long.class);

	private final ObjectProvider<StringRedisTemplate> redisProvider;

	public InventoryStock(ObjectProvider<StringRedisTemplate> redisProvider) {
		this.redisProvider = redisProvider;
	}

	public Take take(UUID ticketTypeId, int quantity) {
		StringRedisTemplate redis = redisProvider.getIfAvailable();
		if (redis == null) {
			return Take.MISSING;
		}
		try {
			Long result = redis.execute(TAKE, List.of(key(ticketTypeId)), Integer.toString(quantity));
			if (result == null || result == -2L) {
				return Take.MISSING;
			}
			return result < 0 ? Take.SHORT : Take.ENOUGH;
		} catch (RuntimeException ex) {
			log.warn("[inventory] Redis không trừ được tồn kho: {}", ex.getMessage());
			return Take.MISSING;
		}
	}

	public void giveBack(UUID ticketTypeId, int quantity) {
		StringRedisTemplate redis = redisProvider.getIfAvailable();
		if (redis == null) {
			return;
		}
		try {
			String key = key(ticketTypeId);
			if (Boolean.TRUE.equals(redis.hasKey(key))) {
				redis.opsForValue().increment(key, quantity);
			}
		} catch (RuntimeException ex) {
			log.warn("[inventory] Redis không trả được tồn kho: {}", ex.getMessage());
		}
	}

	public void publish(UUID ticketTypeId, int available) {
		write(ticketTypeId, available);
	}

	public void republishEvent(jakarta.persistence.EntityManager entityManager, UUID eventId) {
		@SuppressWarnings("unchecked")
		java.util.List<Object[]> rows = entityManager.createNativeQuery("""
				SELECT id, total_quantity - held_quantity - sold_quantity
				FROM ticket_types
				WHERE event_id = :eventId AND is_deleted = false
				""")
				.setParameter("eventId", eventId)
				.getResultList();
		for (Object[] row : rows) {
			UUID id = row[0] instanceof UUID uuid ? uuid : UUID.fromString(row[0].toString());
			write(id, ((Number) row[1]).intValue());
		}
	}

	private void write(UUID ticketTypeId, int available) {
		StringRedisTemplate redis = redisProvider.getIfAvailable();
		if (redis == null) {
			return;
		}
		try {
			redis.opsForValue().set(key(ticketTypeId), Integer.toString(Math.max(available, 0)));
		} catch (RuntimeException ex) {
			log.warn("[inventory] Redis không ghi được tồn kho: {}", ex.getMessage());
		}
	}

	public Integer read(UUID ticketTypeId) {
		StringRedisTemplate redis = redisProvider.getIfAvailable();
		if (redis == null) {
			return null;
		}
		try {
			String value = redis.opsForValue().get(key(ticketTypeId));
			return value == null ? null : Integer.valueOf(value);
		} catch (RuntimeException ex) {
			log.warn("[inventory] Redis không đọc được tồn kho: {}", ex.getMessage());
			return null;
		}
	}

	private static String key(UUID ticketTypeId) {
		return "flash-sale:inventory:" + ticketTypeId;
	}
}
