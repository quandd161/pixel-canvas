package dev.pixelcanvas.canvas;

import java.time.Duration;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class HeatmapController {

	/** @param counts how often each block was painted, row by row from the top left */
	record Heatmap(int blockSize, int columns, int[] counts) {
	}

	private static final CacheControl CACHE = CacheControl.maxAge(Duration.ofSeconds(5)).cachePublic();

	private final CanvasReplica canvas;

	private final int columns;

	HeatmapController(CanvasReplica canvas, CanvasProperties properties) {
		this.canvas = canvas;
		this.columns = properties.heatColumns();
	}

	@GetMapping("/api/heatmap")
	ResponseEntity<Heatmap> heatmap() {
		return ResponseEntity.ok()
			.cacheControl(CACHE)
			.body(new Heatmap(CanvasProperties.HEAT_BLOCK, columns, canvas.heat()));
	}

}
