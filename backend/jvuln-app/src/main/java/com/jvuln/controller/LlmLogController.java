package com.jvuln.controller;

import com.jvuln.store.LlmRequestLogRepository;
import com.jvuln.store.LlmRequestLogRepository.Summary;
import com.jvuln.store.entity.LlmRequestLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/logs/llm")
class LlmLogController {

    private final LlmRequestLogRepository logs;

    LlmLogController(LlmRequestLogRepository logs) {
        this.logs = logs;
    }

    @GetMapping
    ResponseEntity<Map<String, Object>> list(@RequestParam(defaultValue = "1") int page,
                                             @RequestParam(defaultValue = "20") int size) {
        if (page < 1 || size < 1 || size > 100 || (page - 1L) * size > Integer.MAX_VALUE) {
            return ResponseEntity.badRequest().build();
        }
        Page<Summary> result = logs.findSummaries(PageRequest.of(page - 1, size));
        Map<String, Object> body = new HashMap<>();
        body.put("items", result.getContent());
        body.put("total", result.getTotalElements());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @GetMapping("/{id}")
    ResponseEntity<LlmRequestLog> detail(@PathVariable long id) {
        return logs.findById(id)
                .map(entry -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(entry))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
