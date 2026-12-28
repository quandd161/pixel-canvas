package dev.pixelcanvas.captcha;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * A Cloudflare Turnstile widget. Without the two keys nobody is asked.
 *
 * @param siteKey public, the browser needs it
 * @param verifyUrl where a solved captcha is checked
 * @param passValid how long somebody may paint before they are asked again
 */
@ConfigurationProperties("canvas.captcha")
public record CaptchaProperties(String siteKey, String secretKey, URI verifyUrl, Duration passValid) {

	public CaptchaProperties {
		if (siteKey.isBlank() != secretKey.isBlank()) {
			throw new IllegalArgumentException("canvas.captcha needs both keys, or none to switch it off");
		}
	}

	public boolean enabled() {
		return !siteKey.isBlank();
	}

	/** Not the generated one, which would print the secret. */
	@Override
	public String toString() {
		return "CaptchaProperties[siteKey=" + siteKey + "]";
	}

}
