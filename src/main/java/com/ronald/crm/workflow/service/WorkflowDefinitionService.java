package com.ronald.crm.workflow.service;

import com.ronald.crm.common.exception.NotFoundException;
import com.ronald.crm.metadata.domain.SchemaDefinition;
import com.ronald.crm.workflow.assembler.WorkflowAssembler;
import com.ronald.crm.workflow.domain.WorkflowDefinition;
import com.ronald.crm.workflow.repository.WorkflowDefinitionRepository;
import com.ronald.crm.workflow.validator.WorkflowValidator;
import com.ronald.crm.workflow.validator.WorkflowValidator.Resolved;
import com.ronald.crm.workflow.web.dto.WorkflowDefinitionCreateRequest;
import com.ronald.crm.workflow.web.dto.WorkflowDefinitionResponse;
import com.ronald.crm.workflow.web.dto.WorkflowDefinitionUpdateRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class WorkflowDefinitionService {

    private final WorkflowDefinitionRepository workflowDefinitionRepository;
    private final WorkflowValidator workflowValidator;
    private final WorkflowAssembler workflowAssembler;

    public WorkflowDefinitionResponse create(WorkflowDefinitionCreateRequest request) {
        SchemaDefinition schema = workflowValidator.resolveSchema(request.schemaInternalName());
        Resolved resolved = workflowValidator.validateCreate(schema, request);
        WorkflowDefinition workflow = workflowAssembler.toEntity(schema, request, resolved);
        return workflowAssembler.toResponse(workflowDefinitionRepository.save(workflow));
    }

    @Transactional(readOnly = true)
    public WorkflowDefinitionResponse get(Long id) {
        return workflowAssembler.toResponse(findOrThrow(id));
    }

    @Transactional(readOnly = true)
    public Page<WorkflowDefinitionResponse> list(String schemaInternalName, Pageable pageable) {
        Page<WorkflowDefinition> page = schemaInternalName != null
                ? workflowDefinitionRepository.findBySchemaInternalName(schemaInternalName, pageable)
                : workflowDefinitionRepository.findAll(pageable);
        return page.map(workflowAssembler::toResponse);
    }

    public WorkflowDefinitionResponse update(Long id, WorkflowDefinitionUpdateRequest request) {
        WorkflowDefinition workflow = findOrThrow(id);
        SchemaDefinition schema = workflowValidator.resolveSchema(workflow.getSchemaInternalName());
        Resolved resolved = workflowValidator.validateUpdate(schema, workflow, request);
        workflowAssembler.updateEntity(workflow, request, resolved);
        return workflowAssembler.toResponse(workflowDefinitionRepository.saveAndFlush(workflow));
    }

    public void delete(Long id) {
        workflowDefinitionRepository.delete(findOrThrow(id));
    }

    private WorkflowDefinition findOrThrow(Long id) {
        return workflowDefinitionRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("Workflow not found: " + id));
    }
}
