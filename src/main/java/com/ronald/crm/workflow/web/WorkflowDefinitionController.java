package com.ronald.crm.workflow.web;

import com.ronald.crm.workflow.service.WorkflowDefinitionService;
import com.ronald.crm.workflow.web.dto.WorkflowDefinitionCreateRequest;
import com.ronald.crm.workflow.web.dto.WorkflowDefinitionResponse;
import com.ronald.crm.workflow.web.dto.WorkflowDefinitionUpdateRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/workflows")
@RequiredArgsConstructor
public class WorkflowDefinitionController {

    private final WorkflowDefinitionService workflowDefinitionService;

    @PostMapping
    public ResponseEntity<WorkflowDefinitionResponse> create(@Valid @RequestBody WorkflowDefinitionCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(workflowDefinitionService.create(request));
    }

    @GetMapping
    public Page<WorkflowDefinitionResponse> list(@RequestParam(required = false) String schemaInternalName, Pageable pageable) {
        return workflowDefinitionService.list(schemaInternalName, pageable);
    }

    @GetMapping("/{id}")
    public WorkflowDefinitionResponse get(@PathVariable Long id) {
        return workflowDefinitionService.get(id);
    }

    @PutMapping("/{id}")
    public WorkflowDefinitionResponse update(@PathVariable Long id, @Valid @RequestBody WorkflowDefinitionUpdateRequest request) {
        return workflowDefinitionService.update(id, request);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        workflowDefinitionService.delete(id);
        return ResponseEntity.noContent().build();
    }
}
