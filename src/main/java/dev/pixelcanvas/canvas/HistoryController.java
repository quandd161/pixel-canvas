package dev.pixelcanvas.canvas;

import java.time.Duration;
import java.util.concurrent.Semaphore;

import org.apache.kafka.common.KafkaException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class HistoryController {

	/**
	 * @param id part of the address of the chunks
	 * @param pixels how many pixels were ever painted
	 */
	record Overview(String id, long pixels, int chunkSize) {
	}

	private static final Logger log = LoggerFactory.getLogger(HistoryController.class);

	private final History history;

	private final CanvasReplica canvas;

	private final int chunkSize;

	private final CacheControl shortCache;

	private final CacheControl foreverCache = CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable();

	/** Each read opens a connection to Kafka. Caches answer nearly all requests, so few are enough. */
	private final Semaphore reads = new Semaphore(4);

	HistoryController(History history, CanvasReplica canvas, CanvasProperties properties) {
		this.history = history;
		this.canvas = canvas;
		this.chunkSize = properties.historyChunkSize();
		this.shortCache = CacheControl.maxAge(properties.snapshotMaxAge()).cachePublic();
	}

	@GetMapping("/api/history")
	ResponseEntity<Overview> overview() {
		return ResponseEntity.ok().cacheControl(shortCache).body(new Overview(history.id(), canvas.logLength(), chunkSize));
	}

	@GetMapping("/api/history/{id}/{chunk}")
	ResponseEntity<byte[]> chunk(@PathVariable String id, @PathVariable int chunk) throws InterruptedException {
		long from = (long) chunk * chunkSize;
		long length = canvas.logLength();
		if (!id.equals(history.id()) || chunk < 0 || from >= length) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		boolean full = from + chunkSize <= length;
		reads.acquire();
		try {
			return ResponseEntity.ok()
				.cacheControl(full ? foreverCache : shortCache)
				.contentType(MediaType.APPLICATION_OCTET_STREAM)
				.body(history.read(from, full ? from + chunkSize : length));
		}
		finally {
			reads.release();
		}
	}

	@ExceptionHandler({ KafkaException.class, org.springframework.kafka.KafkaException.class })
	@ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
	void kafkaUnavailable(Exception ex) {
		log.warn("Reading the history failed: {}", ex.toString());
	}

}
