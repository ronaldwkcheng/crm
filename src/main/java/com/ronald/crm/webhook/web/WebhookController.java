package com.ronald.crm.webhook.web;

import com.ronald.crm.common.web.PageDto;
import com.ronald.crm.webhook.domain.WebhookEventType;
import com.ronald.crm.webhook.service.WebhookService;
import com.ronald.crm.webhook.web.dto.WebhookCreateRequest;
import com.ronald.crm.webhook.web.dto.WebhookResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/webhooks")
@RequiredArgsConstructor
public class WebhookController {

    private final WebhookService webhookService;

    @PostMapping
    public ResponseEntity<WebhookResponse> create(@Valid @RequestBody WebhookCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(webhookService.create(request));
    }

    @GetMapping
    public PageDto<WebhookResponse> list(
            @RequestParam(required = false) WebhookEventType eventType,
            @RequestParam(required = false) String schemaInternalName,
            Pageable pageable) {
        return PageDto.of(webhookService.list(eventType, schemaInternalName, pageable));
    }

    @GetMapping("/{id}")
    public WebhookResponse get(@PathVariable Long id) {
        return webhookService.get(id);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        webhookService.delete(id);
        return ResponseEntity.noContent().build();
    }
}
