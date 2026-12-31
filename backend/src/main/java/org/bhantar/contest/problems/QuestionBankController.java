package org.bhantar.contest.problems;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import jakarta.validation.Valid;
import org.bhantar.contest.tenancy.WorkspaceAccess;
import org.bhantar.contest.tenancy.SubscriptionService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;

@RestController
@RequestMapping("/api/v1/question-bank")
@PreAuthorize("hasRole('PERSONAL_CONTEST_MAKER')")
public class QuestionBankController {
    private final QuestionBankService questions;
    private final WorkspaceAccess workspaces;
    private final TestBundleService bundles;
    private final SubscriptionService subscriptions;

    public QuestionBankController(QuestionBankService questions, WorkspaceAccess workspaces, TestBundleService bundles,SubscriptionService subscriptions) {
        this.questions = questions;
        this.workspaces = workspaces;
        this.bundles = bundles;
        this.subscriptions=subscriptions;
    }

    private UUID workspace(JwtAuthenticationToken auth) {
        return workspaces.ownedWorkspace(UUID.fromString(auth.getName()));
    }

    @GetMapping
    public List<Map<String,Object>> list(@RequestParam(defaultValue="0") int offset,
                                        @RequestParam(defaultValue="25") int limit, JwtAuthenticationToken auth) {
        return questions.list(workspace(auth), offset, limit);
    }

    @GetMapping("/{id}")
    public Map<String,Object> detail(@PathVariable UUID id, JwtAuthenticationToken auth) {
        return questions.detail(id, workspace(auth));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> create(@Valid @RequestBody QuestionBankService.NewProblem request, JwtAuthenticationToken auth) throws Exception {
        UUID tenant=workspace(auth);
        subscriptions.requireActive(tenant);
        subscriptions.requireStorage(tenant,request.statementMd().getBytes(StandardCharsets.UTF_8).length);
        return questions.create(request, UUID.fromString(auth.getName()), tenant);
    }

    @PostMapping("/{id}/revisions")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> revision(@PathVariable UUID id, @Valid @RequestBody QuestionBankService.NewRevision request,
                                      JwtAuthenticationToken auth) throws Exception {
        UUID tenant=workspace(auth);
        subscriptions.requireActive(tenant);
        subscriptions.requireStorage(tenant,request.statementMd().getBytes(StandardCharsets.UTF_8).length);
        return questions.revision(id, request, tenant);
    }

    @PostMapping("/{id}/publish")
    @Transactional
    public Map<String,Object> publish(@PathVariable UUID id, JwtAuthenticationToken auth) {
        UUID tenant=workspace(auth);
        subscriptions.requireActive(tenant);
        return questions.publish(id, tenant);
    }

    @PutMapping("/{id}")
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> edit(@PathVariable UUID id, @Valid @RequestBody QuestionBankService.NewProblem request,
                                  JwtAuthenticationToken auth) throws Exception {
        UUID tenant=workspace(auth);
        subscriptions.requireActive(tenant);
        subscriptions.requireStorage(tenant,request.statementMd().getBytes(StandardCharsets.UTF_8).length);
        return questions.edit(id, request, tenant);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void delete(@PathVariable UUID id, JwtAuthenticationToken auth) {
        UUID tenant=workspace(auth);
        subscriptions.requireActive(tenant);
        questions.delete(id, tenant);
    }

    @PostMapping("/test-bundles")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> upload(@Valid @RequestBody TestBundleService.Upload request, JwtAuthenticationToken auth) throws Exception {
        return bundles.upload(request, workspace(auth));
    }

    @PostMapping(path="/test-bundles/zip", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> uploadZip(@RequestPart("file") MultipartFile file, JwtAuthenticationToken auth) throws Exception {
        return bundles.uploadZip(file, workspace(auth));
    }
}
