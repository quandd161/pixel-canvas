package dev.pixelcanvas.limit;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.HexFormat;

/** Turns the address of a client into the key that its limits are counted under. */
public final class ClientAddress {

	private ClientAddress() {
	}

	/**
	 * An IPv4 address counts as it is. For IPv6 only the first 64 bits count: a single customer gets at
	 * least that whole block and could use a new address for every pixel.
	 */
	public static String key(InetSocketAddress client) {
		InetAddress address = client == null ? null : client.getAddress();
		if (address == null) {
			return "unknown";
		}
		return address instanceof Inet6Address ? HexFormat.of().formatHex(address.getAddress(), 0, 8) + "/64"
				: address.getHostAddress();
	}

}
