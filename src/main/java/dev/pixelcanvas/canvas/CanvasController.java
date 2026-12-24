package dev.pixelcanvas.canvas;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class CanvasController {

	private final CanvasStore store;

	private final CacheControl cacheControl;

	CanvasController(CanvasStore store, CanvasProperties properties) {
		this.store = store;
		this.cacheControl = CacheControl.maxAge(properties.snapshotMaxAge()).cachePublic();
	}

	@GetMapping("/api/canvas")
	ResponseEntity<byte[]> canvas() {
		return ResponseEntity.ok()
			.cacheControl(cacheControl)
			.contentType(MediaType.APPLICATION_OCTET_STREAM)
			.body(store.snapshot());
	}

}
