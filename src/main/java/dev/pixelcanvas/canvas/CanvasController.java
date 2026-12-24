package dev.pixelcanvas.canvas;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class CanvasController {

	private final CanvasReplica canvas;

	private final CacheControl cacheControl;

	CanvasController(CanvasReplica canvas, CanvasProperties properties) {
		this.canvas = canvas;
		this.cacheControl = CacheControl.maxAge(properties.snapshotMaxAge()).cachePublic();
	}

	@GetMapping("/api/canvas")
	ResponseEntity<byte[]> canvas() {
		return ResponseEntity.ok()
			.cacheControl(cacheControl)
			.contentType(MediaType.APPLICATION_OCTET_STREAM)
			.body(canvas.snapshot());
	}

}
