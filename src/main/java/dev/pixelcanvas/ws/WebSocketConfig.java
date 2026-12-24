package dev.pixelcanvas.ws;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

@Configuration
@EnableWebSocket
class WebSocketConfig implements WebSocketConfigurer {

	private final CanvasWebSocketHandler handler;

	WebSocketConfig(CanvasWebSocketHandler handler) {
		this.handler = handler;
	}

	@Override
	public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
		// Browsers may connect from the same origin only, which is Spring's default.
		registry.addHandler(handler, "/ws");
	}

	@Bean
	ServletServerContainerFactoryBean webSocketContainer() {
		ServletServerContainerFactoryBean container = new ServletServerContainerFactoryBean();
		// A place message is well under 100 bytes. The buffer is per connection, so keep it small.
		container.setMaxTextMessageBufferSize(1024);
		container.setMaxBinaryMessageBufferSize(1024);
		return container;
	}

}
