package com.paranoia.distributed;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("api")
@RequestMapping("/api/v1/analyses")
class JobController {
    private final JobStore store;
    private final Path sourceRoot;
    JobController(JobStore store, @Value("${paranoia.source-root}") String sourceRoot) {
        this.store = store;
        this.sourceRoot = Path.of(sourceRoot).toAbsolutePath().normalize();
    }
    record CreateRequest(String path) {}

    @PostMapping
    ResponseEntity<Map<String, Object>> create(@RequestBody CreateRequest request) {
        if (request.path() == null || request.path().isBlank()) return ResponseEntity.badRequest().build();
        Path path = sourceRoot.resolve(request.path()).normalize();
        if (path.equals(sourceRoot) || !path.startsWith(sourceRoot) || path.isAbsolute() && Path.of(request.path()).isAbsolute())
            return ResponseEntity.badRequest().build();
        UUID id = store.create(sourceRoot.relativize(path).toString());
        return ResponseEntity.accepted().location(URI.create("/api/v1/analyses/" + id))
            .body(Map.of("id", id, "status", "QUEUED"));
    }
    @GetMapping("/{id}") Map<String, Object> get(@PathVariable UUID id) { return store.get(id); }
    @GetMapping("/{id}/findings") List<Map<String, Object>> findings(@PathVariable UUID id,
        @RequestParam(defaultValue="100") int limit, @RequestParam(defaultValue="0") int offset) {
        if (limit < 1 || limit > 500 || offset < 0) throw new IllegalArgumentException("Invalid pagination");
        return store.findings(id, limit, offset);
    }
    @PostMapping("/{id}/cancel") ResponseEntity<Void> cancel(@PathVariable UUID id) {
        return store.cancel(id) ? ResponseEntity.noContent().build() : ResponseEntity.status(HttpStatus.CONFLICT).build();
    }
    @ExceptionHandler(JobStore.JobNotFoundException.class)
    ResponseEntity<Void> missing() { return ResponseEntity.notFound().build(); }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Void> invalid() { return ResponseEntity.badRequest().build(); }
}
