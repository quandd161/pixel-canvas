package dev.pixelcanvas.canvas;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class CanvasController {

	private final CanvasStore store;

	CanvasController(CanvasStore store) {
		this.store = store;
	}

	@GetMapping("/api/canvas")
	ResponseEntity<byte[]> canvas() {
		return ResponseEntity.ok()
			.cacheControl(CacheControl.noStore())
			.contentType(MediaType.APPLICATION_OCTET_STREAM)
			.body(store.snapshot());
	}

}
