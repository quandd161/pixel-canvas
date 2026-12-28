package dev.pixelcanvas;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class PixelCanvasApplication {

	public static void main(String[] args) {
		// Tomcat has three buffers of this size for every WebSocket. With the default of 8 KB, 10,000 viewers
		// need 240 MB for them, although no message from a client is longer than a few hundred bytes. Tomcat
		// reads it only once, so it has to be set before anything else.
		System.setProperty("org.apache.tomcat.websocket.DEFAULT_BUFFER_SIZE", "1024");
		SpringApplication.run(PixelCanvasApplication.class, args);
	}

}
