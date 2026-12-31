package org.bhantar.contest.repositories;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.bhantar.contest.contests.PrivateContestAccess;
import org.bhantar.contest.tenancy.SubscriptionService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/repositories")
@PreAuthorize("hasAnyRole('SUPER_ADMIN','PERSONAL_CONTEST_MAKER')")
public class RepositoryQuestionController {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final PrivateContestAccess access;
    private final SubscriptionService subscriptions;
    private final Path artifacts;

    public RepositoryQuestionController(JdbcTemplate db,ObjectMapper json,PrivateContestAccess access,SubscriptionService subscriptions,@Value("${app.artifact-root}") String root) {
        this.db=db; this.json=json; this.access=access;this.subscriptions=subscriptions; this.artifacts=Path.of(root).toAbsolutePath().normalize();
    }

    public record Test(@NotNull @Size(max=65536) String input,@NotNull @Size(max=65536) String expected) {}
    public record Variant(@NotBlank String entrypoint,@NotEmpty @Size(max=100) List<String> editablePaths,@Size(max=100) List<String> restrictedPaths) {}
    public record Template(@NotBlank @Size(max=160) String slug,@NotBlank @Size(max=160) String repositoryName,
                           @NotBlank @Size(max=200000) String statementMd,@NotBlank String difficulty,String visibility,
                           @NotBlank String entrypoint,@NotEmpty @Size(max=100) List<String> editablePaths,
                           @Size(max=100) List<String> restrictedPaths,@NotEmpty @Size(max=5) List<@Valid Test> publicTests,
                           @NotNull UUID hiddenBundleId,@Min(1) @Max(15) int executionSeconds,
                           Boolean aiEnabled,@Min(0) @Max(100) int aiRequestAllowance,
                           @Min(5) @Max(10) Integer seededBugCount,@Min(5) @Max(180) Integer estimatedMinutes,Map<String,@Valid Variant> variants) {}

    @PostMapping(consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> create(@Valid @RequestPart("metadata") Template request,@RequestPart("file") MultipartFile archive,JwtAuthenticationToken auth) throws Exception {
        UUID scope=access.scope(auth), owner=UUID.fromString(auth.getName()),id=UUID.randomUUID();
        subscriptions.requireActive(scope);
        String visibility=validate(request,scope);
        Map<String,String> files=RepositoryArchive.read(archive);
        subscriptions.requireStorage(scope,files.entrySet().stream().mapToLong(entry->entry.getKey().getBytes(StandardCharsets.UTF_8).length+entry.getValue().getBytes(StandardCharsets.UTF_8).length).sum());
        db.update("INSERT INTO problems(id,owner_id,slug,question_type,category,difficulty,visibility,workspace_id) VALUES (?,?,?,'REPOSITORY','SOFTWARE-ENGINEERING',?,?,?)",id,owner,request.slug(),request.difficulty(),visibility,scope);
        UUID revision=write(id,1,request,files);
        db.update("UPDATE problems SET status='PUBLISHED',current_revision_id=? WHERE id=?",revision,id);
        return Map.of("id",id,"revisionId",revision,"status","PUBLISHED");
    }

    @PutMapping(path="/{id}",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> edit(@PathVariable UUID id,@Valid @RequestPart("metadata") Template request,@RequestPart("file") MultipartFile archive,JwtAuthenticationToken auth) throws Exception {
        UUID scope=access.scope(auth);
        subscriptions.requireActive(scope);
        String visibility=validate(request,scope);
        String slug=db.queryForList("SELECT slug FROM problems WHERE id=? AND workspace_id IS NOT DISTINCT FROM ?::uuid AND question_type='REPOSITORY' AND status='PUBLISHED' FOR UPDATE",String.class,id,scope).stream().findFirst().orElseThrow(RepositoryQuestionController::unavailable);
        if(!slug.equals(request.slug())) throw new IllegalArgumentException("The question slug is immutable");
        Map<String,String> files=RepositoryArchive.read(archive);
        subscriptions.requireStorage(scope,files.entrySet().stream().mapToLong(entry->entry.getKey().getBytes(StandardCharsets.UTF_8).length+entry.getValue().getBytes(StandardCharsets.UTF_8).length).sum());
        int number=db.queryForObject("SELECT max(revision_no)+1 FROM problem_revisions WHERE problem_id=?",Integer.class,id);
        UUID revision=write(id,number,request,files);
        db.update("UPDATE problems SET current_revision_id=?,difficulty=?,visibility=? WHERE id=?",revision,request.difficulty(),visibility,id);
        return Map.of("id",id,"revisionId",revision,"status","PUBLISHED");
    }

    @GetMapping("/{id}")
    public Map<String,Object> detail(@PathVariable UUID id,JwtAuthenticationToken auth) {
        return db.queryForList("""
            SELECT p.id,p.slug,p.difficulty,p.visibility,r.statement_md,t.repository_name,t.environment_profile,t.entrypoint,
            t.editable_paths::text AS editable_paths,t.restricted_paths::text AS restricted_paths,t.public_tests::text AS public_tests,
                   t.execution_seconds,t.ai_enabled,t.ai_request_allowance,t.seeded_bug_count,t.estimated_minutes,(SELECT count(*) FROM repository_variants v WHERE v.revision_id=r.id) AS framework_count,
                   (SELECT jsonb_object_agg(v.framework,jsonb_build_object('entrypoint',v.entrypoint,'editablePaths',v.editable_paths,'restrictedPaths',v.restricted_paths))::text FROM repository_variants v WHERE v.revision_id=r.id) AS variants,r.bundle_id AS hidden_bundle_id
            FROM problems p JOIN problem_revisions r ON r.id=p.current_revision_id JOIN repository_templates t ON t.revision_id=r.id
            WHERE p.id=? AND p.workspace_id IS NOT DISTINCT FROM ?::uuid AND p.status='PUBLISHED'
            """,id,access.scope(auth)).stream().findFirst().orElseThrow(RepositoryQuestionController::unavailable);
    }

    private String validate(Template request,UUID scope) throws Exception {
        String visibility=request.visibility()==null?(scope==null?"PUBLIC":"PRIVATE"):request.visibility();
        if(!request.slug().matches("[a-z0-9]+(?:-[a-z0-9]+)*")||!List.of("EASY","MEDIUM","HARD").contains(request.difficulty())
            ||!List.of("PUBLIC","PRIVATE").contains(visibility)||(scope!=null&&!visibility.equals("PRIVATE"))) throw new IllegalArgumentException("Invalid repository question metadata");
        String storage=db.queryForList("SELECT storage_key FROM test_bundles WHERE id=? AND workspace_id IS NOT DISTINCT FROM ?::uuid",String.class,request.hiddenBundleId(),scope).stream().findFirst().orElseThrow(()->new IllegalArgumentException("Hidden test bundle unavailable"));
        Path manifest=artifacts.resolve(storage).resolve("manifest.txt").normalize();
        if(!manifest.startsWith(artifacts)||!Files.isRegularFile(manifest)) throw new IllegalArgumentException("Hidden test bundle unavailable");
        long cases=Files.readAllLines(manifest).stream().skip(1).filter(line->!line.isBlank()).count();
        if(cases<1||cases>20) throw new IllegalArgumentException("Repository assessments require 1–20 hidden tests");
        if(!RepositoryArchive.path(request.entrypoint(),true).endsWith(".py")) throw new IllegalArgumentException("Python entrypoint required");
        if(Boolean.TRUE.equals(request.aiEnabled())&&request.aiRequestAllowance()<1) throw new IllegalArgumentException("AI allowance required when enabled");
        return visibility;
    }

    private UUID write(UUID problem,int number,Template request,Map<String,String> files) throws Exception {
        List<String> allowed=request.editablePaths().stream().map(RepositoryArchive::rule).distinct().toList();
        List<String> restricted=request.restrictedPaths()==null?List.of():request.restrictedPaths().stream().map(RepositoryArchive::rule).distinct().toList();
        Map<String,String> baseFiles=new java.util.LinkedHashMap<>(files);
        if(request.variants()!=null) {
            if(!request.variants().keySet().equals(java.util.Set.of("FASTAPI","SPRING_BOOT","EXPRESS"))) throw new IllegalArgumentException("Provide all three framework variants");
            baseFiles.keySet().removeIf(path->request.variants().keySet().stream().anyMatch(framework->path.startsWith(framework+"/")));
            if(baseFiles.isEmpty())files.forEach((path,content)->{if(path.startsWith("FASTAPI/"))baseFiles.put(path.substring(8),content);});
        }
        if(!baseFiles.containsKey(request.entrypoint())||baseFiles.keySet().stream().noneMatch(file->RepositoryArchive.editable(file,allowed,restricted))) throw new IllegalArgumentException("Entrypoint and at least one editable file must exist");
        String fileJson=json.writeValueAsString(baseFiles), tests=json.writeValueAsString(request.publicTests());
        String metadata=json.writeValueAsString(Map.of("questionType","REPOSITORY","category","SOFTWARE-ENGINEERING","difficulty",request.difficulty()));
        String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsString(List.of(request,files)).getBytes(StandardCharsets.UTF_8)));
        UUID revision=UUID.randomUUID();
        db.update("INSERT INTO problem_revisions(id,problem_id,revision_no,statement_md,limits_json,checker_type,bundle_id,immutable_hash,question_metadata) VALUES (?,?,?,?,jsonb_build_object('executionSeconds',?),'EXACT',?,?,?::jsonb)",revision,problem,number,request.statementMd(),request.executionSeconds(),request.hiddenBundleId(),hash,metadata);
        db.update("INSERT INTO repository_templates(revision_id,repository_name,environment_profile,entrypoint,files_json,editable_paths,restricted_paths,public_tests,execution_seconds,ai_enabled,ai_request_allowance,seeded_bug_count,estimated_minutes) VALUES (?,?,'PYTHON_STDIN',?,?::jsonb,?::jsonb,?::jsonb,?::jsonb,?,?,?,?,?)",revision,request.repositoryName(),request.entrypoint(),fileJson,json.writeValueAsString(allowed),json.writeValueAsString(restricted),tests,request.executionSeconds(),Boolean.TRUE.equals(request.aiEnabled()),request.aiRequestAllowance(),request.seededBugCount(),request.estimatedMinutes()==null?45:request.estimatedMinutes());
        if(request.variants()!=null) for(var item:request.variants().entrySet()){
            String framework=item.getKey(),prefix=framework+"/";
            Variant variant=item.getValue();
            Map<String,String> variantFiles=new java.util.LinkedHashMap<>();
            files.forEach((path,content)->{if(path.startsWith(prefix))variantFiles.put(path.substring(prefix.length()),content);});
            List<String> variantAllowed=variant.editablePaths().stream().map(RepositoryArchive::rule).distinct().toList();
            List<String> variantRestricted=variant.restrictedPaths()==null?List.of():variant.restrictedPaths().stream().map(RepositoryArchive::rule).distinct().toList();
            String entry=RepositoryArchive.path(variant.entrypoint(),true);
            String required=switch(framework){case "FASTAPI"->"main.py";case "SPRING_BOOT"->"Main.java";case "EXPRESS"->"main.js";default->throw new IllegalArgumentException("Unknown framework");};
            if(!entry.equals(required)||!variantFiles.containsKey(entry)||variantFiles.keySet().stream().noneMatch(path->RepositoryArchive.editable(path,variantAllowed,variantRestricted))||RepositoryArchive.editable(entry,variantAllowed,variantRestricted)) throw new IllegalArgumentException("Invalid "+framework+" repository");
            db.update("INSERT INTO repository_variants(revision_id,framework,entrypoint,files_json,editable_paths,restricted_paths) VALUES (?,?,?,?::jsonb,?::jsonb,?::jsonb)",revision,framework,entry,json.writeValueAsString(variantFiles),json.writeValueAsString(variantAllowed),json.writeValueAsString(variantRestricted));
        }
        return revision;
    }

    private static ResponseStatusException unavailable(){return new ResponseStatusException(HttpStatus.NOT_FOUND,"Repository question unavailable");}
}
