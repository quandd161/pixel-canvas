package dev.pixelcanvas.captcha;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import dev.pixelcanvas.canvas.CanvasProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Asks Turnstile whether a token is genuine, and accepts each token only once. */
@Component
class CaptchaVerifier {

	enum Result {

		PASSED, FAILED,
		/** Nobody could tell, for example because Turnstile did not answer. */
		UNAVAILABLE

	}

	private static final Logger log = LoggerFactory.getLogger(CaptchaVerifier.class);

	/** Turnstile's own limit for the age of a token. */
	private static final Duration TOKEN_VALID = Duration.ofMinutes(5);

	/** The user's fault. Any other error is ours or Turnstile's, such as a wrong secret key. */
	private static final Set<String> BAD_TOKEN = Set.of("missing-input-response", "invalid-input-response",
			"timeout-or-duplicate");

	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

	/** Invented tokens cost a request too. This keeps a flood of them from piling up. */
	private final Semaphore requests = new Semaphore(50);

	private final CaptchaProperties captcha;

	private final StringRedisTemplate redis;

	private final JsonMapper json;

	private final String keyPrefix;

	CaptchaVerifier(CaptchaProperties captcha, StringRedisTemplate redis, JsonMapper json, CanvasProperties canvas) {
		this.captcha = captcha;
		this.redis = redis;
		this.json = json;
		this.keyPrefix = canvas.keyPrefix() + ":captcha:";
	}

	Result verify(String token) throws InterruptedException {
		if (!requests.tryAcquire(2, TimeUnit.SECONDS)) {
			return Result.UNAVAILABLE;
		}
		try {
			// The address of the user is optional, so Cloudflare does not get it from here.
			String body = json.writeValueAsString(Map.of("secret", captcha.secretKey(), "response", token));
			HttpResponse<String> response = http.send(HttpRequest.newBuilder(captcha.verifyUrl())
				.timeout(Duration.ofSeconds(5))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body))
				.build(), HttpResponse.BodyHandlers.ofString());
			JsonNode answer = json.readTree(response.body());
			if (!answer.path("success").asBoolean(false)) {
				List<String> errors = answer.path("error-codes").valueStream().map(JsonNode::asString).toList();
				if (!errors.isEmpty() && BAD_TOKEN.containsAll(errors)) {
					return Result.FAILED;
				}
				log.warn("Turnstile refused to check a captcha: HTTP {} {}", response.statusCode(), errors);
				return Result.UNAVAILABLE;
			}
			// The keys for testing give everybody the same token.
			boolean testing = answer.path("metadata").path("result_with_testing_key").asBoolean(false);
			return testing || firstUse(token) ? Result.PASSED : Result.FAILED;
		}
		catch (IOException | JacksonException | DataAccessException ex) {
			log.warn("Cannot check a captcha: {}", ex.toString());
			return Result.UNAVAILABLE;
		}
		finally {
			requests.release();
		}
	}

	/**
	 * Turnstile needs a few seconds until it recognizes a token that was used before. In that time one
	 * solved captcha would be enough for any number of invented users.
	 */
	private boolean firstUse(String token) {
		return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(keyPrefix + hash(token), "1", TOKEN_VALID));
	}

	private static String hash(String token) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(UTF_8)));
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}

}
