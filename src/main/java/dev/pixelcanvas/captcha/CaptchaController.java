package dev.pixelcanvas.captcha;

import java.util.EnumMap;
import java.util.Map;

import dev.pixelcanvas.captcha.CaptchaVerifier.Result;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Exchanges a solved captcha for a pass to paint. */
@RestController
class CaptchaController {

	private static final int MAX_TOKEN = 2048; // as documented by Turnstile

	private static final int MAX_USER_ID = 64;

	record Solved(String uid, String token) {
	}

	record Pass(String pass) {
	}

	private final CaptchaProperties captcha;

	private final CaptchaVerifier verifier;

	private final HumanPass passes;

	private final Map<Result, Counter> results = new EnumMap<>(Result.class);

	CaptchaController(CaptchaProperties captcha, CaptchaVerifier verifier, HumanPass passes, MeterRegistry meters) {
		this.captcha = captcha;
		this.verifier = verifier;
		this.passes = passes;
		for (Result result : Result.values()) {
			results.put(result, meters.counter("canvas.captcha", "result", result.name().toLowerCase()));
		}
	}

	@PostMapping("/api/captcha")
	Pass solve(@RequestBody Solved solved) throws InterruptedException {
		if (!captcha.enabled()) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		if (solved.uid() == null || solved.uid().length() > MAX_USER_ID || solved.token() == null
				|| solved.token().isEmpty() || solved.token().length() > MAX_TOKEN) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		}
		Result result = verifier.verify(solved.token());
		results.get(result).increment();
		return switch (result) {
			case PASSED -> new Pass(passes.issue(solved.uid()));
			case FAILED -> throw new ResponseStatusException(HttpStatus.FORBIDDEN);
			case UNAVAILABLE -> throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
		};
	}

}
