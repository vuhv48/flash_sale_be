package io.github.vuhv48.flashsale.service.impl;

import io.github.vuhv48.flashsale.common.api.ErrorStatus;
import io.github.vuhv48.flashsale.common.exception.DomainException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Slf4j
@Component
public class WaitingRoom {

	static final Duration PRESENCE_TTL = Duration.ofSeconds(120);
	static final Duration ADMISSION_TTL = Duration.ofSeconds(300);
	static final Duration CAPTCHA_TTL = Duration.ofSeconds(300);

	private static final DefaultRedisScript<Long> TAKE_ADMISSION = new DefaultRedisScript<>("""
			local ttl = redis.call('PTTL', KEYS[1])
			if ttl < 1 then return -1 end
			redis.call('DEL', KEYS[1])
			return ttl
			""", Long.class);

	private static final DefaultRedisScript<String> ADMIT_ONE = new DefaultRedisScript<>("""
			local member = redis.call('ZRANGE', KEYS[1], 0, 0)
			if #member == 0 then return '' end
			local userId = member[1]
			if redis.call('EXISTS', ARGV[1] .. userId) == 0 then
			  redis.call('ZREM', KEYS[1], userId)
			  return '0'
			end
			redis.call('SET', ARGV[2] .. userId, '1', 'EX', ARGV[3])
			redis.call('ZREM', KEYS[1], userId)
			redis.call('DEL', ARGV[1] .. userId)
			return userId
			""", String.class);

	private final ObjectProvider<StringRedisTemplate> redisProvider;

	public WaitingRoom(ObjectProvider<StringRedisTemplate> redisProvider) {
		this.redisProvider = redisProvider;
	}

	public void markCaptcha(UUID eventId, UUID userId) {
		redis().opsForValue().set(captchaKey(eventId, userId), "1", CAPTCHA_TTL);
	}

	public boolean join(UUID eventId, UUID userId, Instant joinedAt) {
		Boolean added = redis().opsForZSet().addIfAbsent(queueKey(eventId), userId.toString(), joinedAt.toEpochMilli());
		refreshPresence(eventId, userId);
		if (Boolean.TRUE.equals(added)) {
			redis().delete(captchaKey(eventId, userId));
		}
		return Boolean.TRUE.equals(added);
	}

	public boolean hasCaptcha(UUID eventId, UUID userId) {
		return Boolean.TRUE.equals(redis().hasKey(captchaKey(eventId, userId)));
	}

	public void refreshPresence(UUID eventId, UUID userId) {
		redis().opsForValue().set(presenceKey(eventId, userId), "1", PRESENCE_TTL);
	}

	public boolean inQueue(UUID eventId, UUID userId) {
		return redis().opsForZSet().score(queueKey(eventId), userId.toString()) != null;
	}

	public Long rank(UUID eventId, UUID userId) {
		return redis().opsForZSet().rank(queueKey(eventId), userId.toString());
	}

	public long waitingCount(UUID eventId) {
		Long count = redis().opsForZSet().size(queueKey(eventId));
		return count == null ? 0 : count;
	}

	public long admittedCount(UUID eventId) {
		return countKeys(admissionPrefix(eventId) + "*");
	}

	public Instant admissionExpiresAt(UUID eventId, UUID userId) {
		Long seconds = redis().getExpire(admissionKey(eventId, userId));
		if (seconds == null || seconds < 0) {
			return null;
		}
		return Instant.now().plusSeconds(seconds);
	}

	public boolean admitted(UUID eventId, UUID userId) {
		return Boolean.TRUE.equals(redis().hasKey(admissionKey(eventId, userId)));
	}

	public long takeAdmission(UUID eventId, UUID userId) {
		Long ttl = redis().execute(TAKE_ADMISSION, java.util.List.of(admissionKey(eventId, userId)));
		return ttl == null ? -1 : ttl;
	}

	public void restoreAdmission(UUID eventId, UUID userId, long ttlMillis) {
		if (ttlMillis < 1) {
			return;
		}
		try {
			redis().opsForValue().set(admissionKey(eventId, userId), "1", Duration.ofMillis(ttlMillis));
		} catch (RuntimeException ex) {
			log.warn("[queue] không trả lại lượt vào: {}", ex.getMessage());
		}
	}

	public void leave(UUID eventId, UUID userId) {
		StringRedisTemplate redis = redis();
		redis.opsForZSet().remove(queueKey(eventId), userId.toString());
		redis.delete(presenceKey(eventId, userId));
		redis.delete(admissionKey(eventId, userId));
	}

	public int admit(UUID eventId, int rate) {
		if (rate < 1) {
			return 0;
		}
		StringRedisTemplate redis = redis();
		int granted = 0;
		int inspected = 0;
		int budget = rate * 20;
		while (granted < rate && inspected < budget) {
			inspected++;
			String userId = redis.execute(
					ADMIT_ONE,
					java.util.List.of(queueKey(eventId)),
					presencePrefix(eventId),
					admissionPrefix(eventId),
					Long.toString(ADMISSION_TTL.toSeconds()));
			if (userId == null || userId.isEmpty()) {
				break;
			}
			if (!"0".equals(userId)) {
				granted++;
			}
		}
		return granted;
	}

	public void clearQueue(UUID eventId) {
		redis().delete(queueKey(eventId));
	}

	public void clearEvent(UUID eventId) {
		try {
			StringRedisTemplate redis = redis();
			redis.delete(queueKey(eventId));
			deleteKeys(redis, presencePrefix(eventId) + "*");
			deleteKeys(redis, admissionPrefix(eventId) + "*");
		} catch (RuntimeException ex) {
			log.warn("[queue] không xóa được phòng chờ {}: {}", eventId, ex.getMessage());
		}
	}

	private long countKeys(String pattern) {
		long count = 0;
		StringRedisTemplate redis = redis();
		ScanOptions options = ScanOptions.scanOptions().match(pattern).count(200).build();
		try (Cursor<String> cursor = redis.scan(options)) {
			while (cursor.hasNext()) {
				cursor.next();
				count++;
			}
		}
		return count;
	}

	private static void deleteKeys(StringRedisTemplate redis, String pattern) {
		ScanOptions options = ScanOptions.scanOptions().match(pattern).count(200).build();
		try (Cursor<String> cursor = redis.scan(options)) {
			while (cursor.hasNext()) {
				redis.delete(cursor.next());
			}
		}
	}

	private StringRedisTemplate redis() {
		StringRedisTemplate redis = redisProvider.getIfAvailable();
		if (redis == null) {
			throw new DomainException(ErrorStatus.DATA_ACCESS_ERROR, "Phòng chờ tạm thời không dùng được.");
		}
		return redis;
	}

	private static String queueKey(UUID eventId) {
		return "queue:event:" + eventId;
	}

	private static String presenceKey(UUID eventId, UUID userId) {
		return presencePrefix(eventId) + userId;
	}

	private static String admissionKey(UUID eventId, UUID userId) {
		return admissionPrefix(eventId) + userId;
	}

	private static String presencePrefix(UUID eventId) {
		return "queue_presence:" + eventId + ":";
	}

	private static String admissionPrefix(UUID eventId) {
		return "admission:" + eventId + ":";
	}

	private static String captchaKey(UUID eventId, UUID userId) {
		return "captcha_ok:" + eventId + ":" + userId;
	}
}
