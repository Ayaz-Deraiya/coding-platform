package org.bhantar.contest.repositories;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.bhantar.contest.contests.AttemptService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/workspaces")
public class RepositoryWorkspaceController {
    private static String profile(String framework){
        return switch(framework){
            case "FASTAPI" -> "repository-fastapi";
            case "SPRING_BOOT" -> "repository-springboot";
            case "EXPRESS" -> "repository-express";
            default -> "repository-python3";
        };
    }
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final AttemptService attempts;
    private final Path artifacts;

    public RepositoryWorkspaceController(JdbcTemplate db,ObjectMapper json,AttemptService attempts,@Value("${app.artifact-root}") String root) {
        this.db=db; this.json=json; this.attempts=attempts; this.artifacts=Path.of(root).toAbsolutePath().normalize();
    }

    public record Open(UUID contestId,@NotNull UUID problemId,String framework) {}
    public record Save(@NotBlank String path,@NotNull @Size(max=131072) String content,@Min(0) long version) {}
    public record Reset(@NotBlank String path,@Min(0) long version) {}
    private record Access(UUID id,UUID attempt,UUID contest,UUID revision,UUID user,UUID tenant,boolean privateAssessment,long version,String framework) {}

    @PostMapping
    @Transactional
    public Map<String,Object> open(@Valid @RequestBody Open request,JwtAuthenticationToken auth) {
        UUID user=UUID.fromString(auth.getName()), attempt=request.contestId()==null?null:attempts.requireActive(request.contestId(),user);
        UUID revision=revision(request.contestId(),request.problemId(),attempt);
        List<String> available=db.queryForList("SELECT framework FROM repository_variants WHERE revision_id=? ORDER BY CASE framework WHEN 'FASTAPI' THEN 1 ELSE 2 END",String.class,revision);
        String framework=request.framework()==null?(available.isEmpty()?"PYTHON_STDIN":available.getFirst()):request.framework();
        if(!available.isEmpty()&&!available.contains(framework))throw unavailable();
        if(!Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM repository_framework_templates WHERE revision_id=? AND framework=?)",Boolean.class,revision,framework)))throw unavailable();
        UUID id=UUID.randomUUID();
        int created=db.update("INSERT INTO contestant_workspaces(id,attempt_id,revision_id,practice_user_id,framework) VALUES (?,?,?,?,?) ON CONFLICT DO NOTHING",id,attempt,revision,attempt==null?user:null,framework);
        if(created==1) db.update("INSERT INTO contestant_workspace_files(workspace_id,path,content) SELECT ?,key,value FROM repository_framework_templates CROSS JOIN LATERAL jsonb_each_text(files_json) WHERE revision_id=? AND framework=?",id,revision,framework);
        else id=attempt==null?db.queryForObject("SELECT id FROM contestant_workspaces WHERE practice_user_id=? AND revision_id=? AND framework=?",UUID.class,user,revision,framework):db.queryForObject("SELECT id FROM contestant_workspaces WHERE attempt_id=? AND revision_id=? AND framework=?",UUID.class,attempt,revision,framework);
        return Map.of("id",id);
    }

    @GetMapping("/frameworks")
    public List<String> frameworks(@RequestParam UUID problemId,@RequestParam(required=false) UUID contestId,JwtAuthenticationToken auth){
        if(contestId!=null&&auth==null)throw unavailable();
        UUID attempt=contestId==null?null:attempts.requireActive(contestId,UUID.fromString(auth.getName()));
        UUID revision=revision(contestId,problemId,attempt);
        List<String> choices=db.queryForList("SELECT framework FROM repository_variants WHERE revision_id=? ORDER BY CASE framework WHEN 'FASTAPI' THEN 1 WHEN 'SPRING_BOOT' THEN 2 ELSE 3 END",String.class,revision);
        return choices.isEmpty()?List.of("PYTHON_STDIN"):choices;
    }

    private UUID revision(UUID contestId,UUID problemId,UUID attempt){
        return (attempt==null?db.queryForList("SELECT p.current_revision_id FROM problems p JOIN repository_templates t ON t.revision_id=p.current_revision_id WHERE p.id=? AND p.workspace_id IS NULL AND p.visibility='PUBLIC' AND p.status='PUBLISHED' AND p.question_type='REPOSITORY'",UUID.class,problemId):db.queryForList("SELECT cp.problem_revision_id FROM contest_problems cp JOIN problem_revisions r ON r.id=cp.problem_revision_id JOIN repository_templates t ON t.revision_id=r.id WHERE cp.contest_id=? AND r.problem_id=?",UUID.class,contestId,problemId))
            .stream().findFirst().orElseThrow(RepositoryWorkspaceController::unavailable);
    }

    @GetMapping("/{id}")
    @Transactional(readOnly=false)
    public Map<String,Object> detail(@PathVariable UUID id,JwtAuthenticationToken auth) throws Exception {
        Access scope=access(id,auth,false);
        Map<String,Object> template=template(scope.revision(),scope.framework());
        Map<String,String> origin=json.readValue((String)template.remove("original"),new TypeReference<>(){});
        Map<String,String> files=workspaceFiles(id,origin);
        List<String> allowed=rules(template,"editable_paths"), restricted=rules(template,"restricted_paths");
        return Map.of("id",id,"version",scope.version(),"files",files,"original",origin,
            "editablePaths",allowed,"restrictedPaths",restricted,"repositoryName",template.get("repository_name"),
            "publicTests",json.readTree((String)template.get("public_tests")),"entrypoint",template.get("entrypoint"),"framework",scope.framework());
    }

    @PutMapping("/{id}/files")
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> save(@PathVariable UUID id,@Valid @RequestBody Save request,JwtAuthenticationToken auth) throws Exception {
        Access scope=access(id,auth,true);
        String path=validateEdit(scope,request.path(),request.version());
        if(request.content().getBytes(StandardCharsets.UTF_8).length>RepositoryArchive.MAX_FILE_BYTES||request.content().indexOf('\0')>=0) throw new IllegalArgumentException("File is too large or invalid");
        Map<String,String> files=files(id);
        files.put(path,request.content());
        validateFiles(files);
        db.update("INSERT INTO contestant_workspace_files(workspace_id,path,content) VALUES (?,?,?) ON CONFLICT(workspace_id,path) DO UPDATE SET content=excluded.content",id,path,request.content());
        return changed(scope,path,"WRITE");
    }

    @PostMapping("/{id}/reset")
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> reset(@PathVariable UUID id,@Valid @RequestBody Reset request,JwtAuthenticationToken auth) throws Exception {
        Access scope=access(id,auth,true);
        String path=validateEdit(scope,request.path(),request.version());
        Map<String,String> original=json.readValue((String)template(scope.revision(),scope.framework()).get("original"),new TypeReference<>(){});
        if(original.containsKey(path)) db.update("INSERT INTO contestant_workspace_files(workspace_id,path,content) VALUES (?,?,?) ON CONFLICT(workspace_id,path) DO UPDATE SET content=excluded.content",id,path,original.get(path));
        else db.update("DELETE FROM contestant_workspace_files WHERE workspace_id=? AND path=?",id,path);
        return changed(scope,path,"RESET");
    }

    @PostMapping("/{id}/runs")
    @Transactional(rollbackFor=Exception.class)
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String,Object> run(@PathVariable UUID id,JwtAuthenticationToken auth) throws Exception {
        Access scope=access(id,auth,true);
        if(Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM practice_runs WHERE contest_attempt_id IS NOT DISTINCT FROM ?::uuid AND user_id=? AND problem_revision_id=? AND state IN ('QUEUED','LEASED'))",Boolean.class,scope.attempt(),scope.user(),scope.revision()))) throw new ResponseStatusException(HttpStatus.CONFLICT,"Public tests are already running");
        Map<String,Object> template=template(scope.revision(),scope.framework());
        String snapshot=snapshot(id,template), sourceHash=hash(snapshot);
        UUID run=UUID.randomUUID();
        String input="",expected="";
        db.update("INSERT INTO practice_runs(id,user_id,problem_revision_id,language_profile,source_code,source_sha256,input_text,expected_text,test_sha256,contest_attempt_id) VALUES (?,?,?,?,?,?,?,?,?,?)",
            run,scope.user(),scope.revision(),profile(scope.framework()),snapshot,sourceHash,input,expected,hash(input+"\u0000"+expected),scope.attempt());
        return Map.of("runIds",List.of(run),"version",scope.version());
    }

    @PostMapping("/{id}/submit")
    @Transactional(rollbackFor=Exception.class)
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String,Object> submit(@PathVariable UUID id,@RequestHeader("Idempotency-Key") UUID key,JwtAuthenticationToken auth) throws Exception {
        Access scope=access(id,auth,true);
        String snapshot=snapshot(id,template(scope.revision(),scope.framework())), requestHash=hash(id+":"+snapshot), sourceHash=hash(snapshot);
        List<Map<String,Object>> existing=db.queryForList("SELECT id,state,request_sha256 FROM submissions WHERE user_id=? AND idempotency_key=?",scope.user(),key);
        if(!existing.isEmpty()) {
            if(!requestHash.equals(existing.get(0).get("request_sha256"))) throw new ResponseStatusException(HttpStatus.CONFLICT,"Idempotency key reused");
            return Map.of("submissionId",existing.get(0).get("id"),"status",existing.get(0).get("state"));
        }
        UUID submission=UUID.randomUUID();
        String storage="sources/"+submission+".txt";
        Path file=artifacts.resolve(storage);
        Files.createDirectories(file.getParent());Files.writeString(file,snapshot,StandardCharsets.UTF_8);
        try {
            db.update("INSERT INTO submissions(id,user_id,contest_id,problem_revision_id,language_profile,source_key,source_sha256,idempotency_key,request_sha256,workspace_id,contest_attempt_id,private_assessment) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",submission,scope.user(),scope.contest(),scope.revision(),profile(scope.framework()),storage,sourceHash,key,requestHash,scope.tenant(),scope.attempt(),scope.privateAssessment());
            db.update("INSERT INTO judge_jobs(id,submission_id,attempt_no,priority) VALUES (?,?,1,0)",UUID.randomUUID(),submission);
            db.update("INSERT INTO outbox_events(id,aggregate_id,event_type,payload_json) VALUES (?,?,'SUBMISSION_QUEUED','{}'::jsonb)",UUID.randomUUID(),submission);
        } catch(Exception ex){Files.deleteIfExists(file);throw ex;}
        return Map.of("submissionId",submission,"status","QUEUED","version",scope.version());
    }

    private Access access(UUID id,JwtAuthenticationToken auth,boolean lock) {
        UUID user=UUID.fromString(auth.getName());
        Map<String,Object> row=db.queryForList("SELECT w.attempt_id,w.revision_id,w.version,w.framework,a.contest_id,c.workspace_id,c.visibility FROM contestant_workspaces w LEFT JOIN contest_attempts a ON a.id=w.attempt_id LEFT JOIN contests c ON c.id=a.contest_id JOIN problem_revisions r ON r.id=w.revision_id JOIN problems p ON p.id=r.problem_id WHERE w.id=? AND (a.user_id=? OR (w.practice_user_id=? AND p.visibility='PUBLIC' AND p.status='PUBLISHED' AND p.workspace_id IS NULL))",id,user,user).stream().findFirst().orElseThrow(RepositoryWorkspaceController::unavailable);
        UUID contest=(UUID)row.get("contest_id"),attempt=contest==null?null:attempts.requireActive(contest,user);
        if(!java.util.Objects.equals(attempt,row.get("attempt_id"))) throw unavailable();
        long version=((Number)row.get("version")).longValue();
        if(lock) version=db.queryForObject("SELECT version FROM contestant_workspaces WHERE id=? FOR UPDATE",Long.class,id);
        return new Access(id,attempt,contest,(UUID)row.get("revision_id"),user,(UUID)row.get("workspace_id"),"PRIVATE".equals(row.get("visibility")),version,(String)row.get("framework"));
    }

    private String validateEdit(Access scope,String input,long version) throws Exception {
        String path=RepositoryArchive.path(input,true);
        if(scope.version()!=version) throw new ResponseStatusException(HttpStatus.CONFLICT,"Workspace changed; reload before saving");
        Map<String,Object> template=template(scope.revision(),scope.framework());
        if(!RepositoryArchive.editable(path,rules(template,"editable_paths"),rules(template,"restricted_paths"))) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"File is restricted");
        return path;
    }

    private Map<String,Object> changed(Access scope,String path,String operation) {
        long version=scope.version()+1;
        db.update("UPDATE contestant_workspaces SET version=?,updated_at=now() WHERE id=?",version,scope.id());
        db.update("INSERT INTO repository_changes(workspace_id,version,path,operation) VALUES (?,?,?,?)",scope.id(),version,path,operation);
        return Map.of("version",version,"path",path);
    }

    private Map<String,Object> template(UUID revision,String framework) {
        return db.queryForMap("SELECT repository_name,entrypoint,files_json::text AS original,editable_paths::text AS editable_paths,restricted_paths::text AS restricted_paths,public_tests::text AS public_tests,execution_seconds,framework FROM repository_framework_templates WHERE revision_id=? AND framework=?",revision,framework);
    }
    private List<String> rules(Map<String,Object> row,String key) throws Exception {return json.readValue((String)row.get(key),new TypeReference<>(){});}
    private Map<String,String> files(UUID id) {
        Map<String,String> files=new LinkedHashMap<>();
        for(var row:db.queryForList("SELECT path,content FROM contestant_workspace_files WHERE workspace_id=? ORDER BY path",id))files.put((String)row.get("path"),(String)row.get("content"));
        return files;
    }
    private Map<String,String> workspaceFiles(UUID id,Map<String,String> original) {
        Map<String,String> files=files(id);
        original.forEach((path,content)->{
            if(path.startsWith("tests/")||path.startsWith("src/test/"))files.putIfAbsent(path,content);
        });
        return files;
    }
    private static void validateFiles(Map<String,String> files) {
        RepositoryArchive.validateTree(files.keySet());
        if(files.size()>RepositoryArchive.MAX_FILES||files.values().stream().mapToLong(value->value.getBytes(StandardCharsets.UTF_8).length).sum()>RepositoryArchive.MAX_TOTAL_BYTES) throw new IllegalArgumentException("Workspace exceeds repository limits");
    }
    private String snapshot(UUID id,Map<String,Object> template) throws Exception {
        Map<String,String> original=json.readValue((String)template.get("original"),new TypeReference<>(){});
        return json.writeValueAsString(Map.of("entrypoint",template.get("entrypoint"),"executionSeconds",template.get("execution_seconds"),"framework",template.get("framework"),"files",workspaceFiles(id,original)));
    }
    private static String hash(String value) throws Exception {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
    private static ResponseStatusException unavailable() {return new ResponseStatusException(HttpStatus.NOT_FOUND,"Workspace unavailable");}
}
