package dev.pixelcanvas.captcha;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.stereotype.Component;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * What a user gets for solving a captcha, and sends with every pixel: the time until which it is valid,
 * and a signature. Every node can check it without asking anybody. It is bound to one user, so passing it
 * on gains nothing: all who use it share the cooldown of that user.
 */
@Component
public class HumanPass {

	private static final String ALGORITHM = "HmacSHA256";

	private final CaptchaProperties captcha;

	HumanPass(CaptchaProperties captcha) {
		this.captcha = captcha;
	}

	String issue(String userId) {
		long validUntil = System.currentTimeMillis() + captcha.passValid().toMillis();
		return validUntil + "." + sign(userId, validUntil);
	}

	/** Always true when captchas are switched off. */
	public boolean allows(String userId, String pass) {
		if (!captcha.enabled()) {
			return true;
		}
		int dot = pass == null ? -1 : pass.indexOf('.');
		if (dot < 0) {
			return false;
		}
		try {
			long validUntil = Long.parseLong(pass.substring(0, dot));
			return validUntil > System.currentTimeMillis()
					&& MessageDigest.isEqual(sign(userId, validUntil).getBytes(UTF_8), pass.substring(dot + 1).getBytes(UTF_8));
		}
		catch (NumberFormatException ex) {
			return false;
		}
	}

	private String sign(String userId, long validUntil) {
		try {
			Mac mac = Mac.getInstance(ALGORITHM);
			mac.init(new SecretKeySpec(captcha.secretKey().getBytes(UTF_8), ALGORITHM));
			byte[] signature = mac.doFinal(("human-pass|" + userId + "|" + validUntil).getBytes(UTF_8));
			return Base64.getUrlEncoder().withoutPadding().encodeToString(signature);
		}
		catch (GeneralSecurityException ex) {
			throw new IllegalStateException(ex);
		}
	}

}
