package org.bhantar.contest.problems;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class QuestionBankService {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final TestBundleService bundles;

    public QuestionBankService(JdbcTemplate db, ObjectMapper json,TestBundleService bundles) {
        this.db = db;
        this.json = json;
        this.bundles=bundles;
    }

    public record NewProblem(@NotBlank @Size(max=160) String slug, @NotBlank @Size(max=200000) String statementMd,
                             String questionType, String category, String difficulty, String visibility,
                             List<String> mcqOptions, List<Integer> correctOptions, Boolean multipleCorrect, UUID bundleId,
                             List<String> topicTags, String explanation, Map<String,String> starterCode, Integer timeLimitMs,
                             Integer memoryLimitMiB, Boolean partialScoring, Integer positiveMarks, Integer negativeMarks) {}
    public record NewRevision(@NotBlank @Size(max=200000) String statementMd, UUID bundleId) {}
    private record Metadata(String type, String category, String difficulty, String visibility,
                            List<String> options, List<Integer> answers, boolean multiple,List<String> tags,String explanation,
                            Map<String,String> starter,int timeLimitMs,int memoryLimitMiB,boolean partial,int positive,int negative) {}

    public List<Map<String,Object>> list(UUID workspace, int offset, int limit) {
        if (offset < 0 || limit < 1 || limit > 100) throw new IllegalArgumentException("Invalid pagination");
        return db.queryForList("""
            SELECT p.id,p.slug,p.status,p.question_type,p.category,p.difficulty,p.visibility,
                   r.statement_md,r.mcq_options::text AS mcq_options,r.mcq_multiple,r.id AS revision_id,r.topic_tags::text AS topic_tags,r.positive_marks,r.negative_marks,r.partial_scoring,
                   coalesce(t.ai_enabled,false) AS ai_enabled
            FROM problems p JOIN problem_revisions r ON r.id=coalesce(p.current_revision_id,
                (SELECT pr.id FROM problem_revisions pr WHERE pr.problem_id=p.id ORDER BY pr.revision_no DESC LIMIT 1))
            LEFT JOIN repository_templates t ON t.revision_id=r.id
            WHERE p.workspace_id IS NOT DISTINCT FROM ?::uuid AND p.status<>'DISABLED'
            ORDER BY p.catalog_order LIMIT ? OFFSET ?
            """, workspace, limit, offset);
    }

    public Map<String,Object> detail(UUID id, UUID workspace) {
        return db.queryForList("""
            SELECT p.id,p.slug,p.status,p.question_type,p.category,p.difficulty,p.visibility,
                   r.statement_md,r.mcq_options::text AS mcq_options,r.mcq_correct_options::text AS correct_options,
                   r.mcq_multiple,r.bundle_id,r.id AS revision_id,r.revision_no,r.topic_tags::text AS topic_tags,r.explanation,
                   r.starter_code::text AS starter_code,r.limits_json::text AS limits_json,r.positive_marks,r.negative_marks,r.partial_scoring
            FROM problems p JOIN problem_revisions r ON r.id=coalesce(p.current_revision_id,
                (SELECT pr.id FROM problem_revisions pr WHERE pr.problem_id=p.id ORDER BY pr.revision_no DESC LIMIT 1))
            WHERE p.id=? AND p.workspace_id IS NOT DISTINCT FROM ?::uuid AND p.status<>'DISABLED'
            """, id, workspace).stream().findFirst().orElseThrow(QuestionBankService::unavailable);
    }

    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> create(NewProblem request, UUID owner, UUID workspace) throws Exception {
        Metadata metadata = validate(request, workspace);
        checkBundle(request.bundleId(), workspace, metadata.type());
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO problems(id,owner_id,slug,question_type,category,difficulty,visibility,workspace_id) VALUES (?,?,?,?,?,?,?,?)",
            id,owner,request.slug(),metadata.type(),metadata.category(),metadata.difficulty(),metadata.visibility(),workspace);
        UUID revision = writeRevision(id, 1, request.statementMd(), request.bundleId(), metadata);
        return Map.of("id",id,"revisionId",revision,"status","DRAFT");
    }

    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> revision(UUID id, NewRevision request, UUID workspace) throws Exception {
        Map<String,Object> problem = lock(id, workspace);
        if (!"DRAFT".equals(problem.get("status"))) throw new ResponseStatusException(HttpStatus.CONFLICT,"Question is not a draft");
        if (!"CODING".equals(problem.get("question_type"))) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Coding question required");
        checkBundle(request.bundleId(), workspace, "CODING");
        Map<String,Object> previous=detail(id,workspace);
        var limits=json.readTree((String)previous.get("limits_json"));
        Metadata metadata = new Metadata("CODING",(String)problem.get("category"),(String)problem.get("difficulty"),
            (String)problem.get("visibility"),List.of(),List.of(),false,json.readValue((String)previous.get("topic_tags"),new TypeReference<>(){}),
            (String)previous.get("explanation"),json.readValue((String)previous.get("starter_code"),new TypeReference<>(){}),limits.path("timeLimitMs").asInt(5000),limits.path("memoryLimitMiB").asInt(512),Boolean.TRUE.equals(previous.get("partial_scoring")),((Number)previous.get("positive_marks")).intValue(),0);
        int number = nextRevision(id);
        UUID revision = writeRevision(id, number, request.statementMd(), request.bundleId(), metadata);
        return Map.of("revisionId",revision,"revisionNo",number);
    }

    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> edit(UUID id, NewProblem request, UUID workspace) throws Exception {
        Map<String,Object> existing = lock(id, workspace);
        Metadata metadata = validate(request, workspace);
        if (!request.slug().equals(existing.get("slug")) || !metadata.type().equals(existing.get("question_type")))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"The existing slug and question type must be retained");
        UUID bundle = request.bundleId();
        if (metadata.type().equals("CODING") && bundle == null) {
            bundle = db.queryForObject("SELECT bundle_id FROM problem_revisions WHERE problem_id=? ORDER BY revision_no DESC LIMIT 1",UUID.class,id);
        }
        checkBundle(bundle, workspace, metadata.type());
        boolean published = "PUBLISHED".equals(existing.get("status"));
        if (published && metadata.type().equals("CODING") && bundle == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Attach a test bundle first");
        UUID revision = writeRevision(id, nextRevision(id), request.statementMd(), bundle, metadata);
        db.update("UPDATE problems SET category=?,difficulty=?,visibility=?,current_revision_id=? WHERE id=? AND workspace_id IS NOT DISTINCT FROM ?::uuid",
            metadata.category(),metadata.difficulty(),metadata.visibility(),published?revision:null,id,workspace);
        return Map.of("id",id,"revisionId",revision,"status",existing.get("status"));
    }

    @Transactional
    public Map<String,Object> publish(UUID id, UUID workspace) {
        Map<String,Object> problem = lock(id, workspace);
        if ("PUBLISHED".equals(problem.get("status"))) {
            return Map.of("status","PUBLISHED","revisionId",problem.get("current_revision_id"));
        }
        String query = "MCQ".equals(problem.get("question_type"))
            ? "SELECT id FROM problem_revisions WHERE problem_id=? AND mcq_correct_options<>'[]'::jsonb AND revision_no=(SELECT max(revision_no) FROM problem_revisions WHERE problem_id=?)"
            : "SELECT id FROM problem_revisions WHERE problem_id=? AND bundle_id IS NOT NULL AND revision_no=(SELECT max(revision_no) FROM problem_revisions WHERE problem_id=?)";
        UUID revision = db.queryForList(query,UUID.class,id,id).stream().findFirst()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,"Complete the question and its evaluation data first"));
        db.update("UPDATE problems SET status='PUBLISHED',current_revision_id=? WHERE id=? AND workspace_id IS NOT DISTINCT FROM ?::uuid",revision,id,workspace);
        return Map.of("status","PUBLISHED","revisionId",revision);
    }

    @Transactional
    public void delete(UUID id, UUID workspace) {
        lock(id, workspace);
        db.update("UPDATE problems SET status='DISABLED' WHERE id=? AND workspace_id IS NOT DISTINCT FROM ?::uuid",id,workspace);
    }

    private Map<String,Object> lock(UUID id, UUID workspace) {
        return db.queryForList("SELECT id,slug,status,question_type,category,difficulty,visibility,current_revision_id FROM problems WHERE id=? AND workspace_id IS NOT DISTINCT FROM ?::uuid AND status<>'DISABLED' FOR UPDATE",id,workspace)
            .stream().findFirst().orElseThrow(QuestionBankService::unavailable);
    }

    private void checkBundle(UUID bundle, UUID workspace, String type) throws Exception {
        if (bundle == null) return;
        if (!type.equals("CODING") || !Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM test_bundles WHERE id=? AND workspace_id IS NOT DISTINCT FROM ?::uuid)",Boolean.class,bundle,workspace)))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Test bundle unavailable");
        if(bundles.testCount(bundle,workspace)>TestBundleService.CODING_TEST_LIMIT)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"A DSA question supports at most 15 test cases");
    }

    private int nextRevision(UUID id) {
        return db.queryForObject("SELECT coalesce(max(revision_no),0)+1 FROM problem_revisions WHERE problem_id=?",Integer.class,id);
    }

    private UUID writeRevision(UUID id, int number, String statement, UUID bundle, Metadata metadata) throws Exception {
        UUID revision = UUID.randomUUID();
        String metadataJson = json.writeValueAsString(Map.of("questionType",metadata.type(),"category",metadata.category(),"difficulty",metadata.difficulty()));
        String limits=json.writeValueAsString(Map.of("timeLimitMs",metadata.timeLimitMs(),"memoryLimitMiB",metadata.memoryLimitMiB()));
        String tags=json.writeValueAsString(metadata.tags()),starter=json.writeValueAsString(metadata.starter());
        String options = json.writeValueAsString(metadata.options());
        String answers = json.writeValueAsString(metadata.answers());
        String content = json.writeValueAsString(List.of(statement,bundle==null?"":bundle.toString(),metadataJson,options,answers,metadata.multiple(),limits,tags,starter,metadata.explanation(),metadata.partial(),metadata.positive(),metadata.negative()));
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        boolean advanced=metadata.type().equals("CODING")&&(metadata.timeLimitMs()!=5000||metadata.memoryLimitMiB()!=512||metadata.partial());
        db.update("INSERT INTO problem_revisions(id,problem_id,revision_no,statement_md,limits_json,checker_type,bundle_id,immutable_hash,mcq_options,mcq_correct_options,mcq_multiple,question_metadata,topic_tags,explanation,starter_code,positive_marks,negative_marks,partial_scoring,advanced_evaluation) VALUES (?,?,?,?,?::jsonb,'EXACT',?,?,?::jsonb,?::jsonb,?,?::jsonb,?::jsonb,?,?::jsonb,?,?,?,?)",
            revision,id,number,statement,limits,bundle,hash,options,answers,metadata.multiple(),metadataJson,tags,metadata.explanation(),starter,metadata.positive(),metadata.negative(),metadata.partial(),advanced);
        return revision;
    }

    private static Metadata validate(NewProblem request, UUID workspace) {
        if (!request.slug().matches("[a-z0-9]+(?:-[a-z0-9]+)*")) throw new IllegalArgumentException("Invalid slug");
        String type = normalized(request.questionType(),"CODING");
        String category = normalized(request.category(),type.equals("CODING")?"DSA":"OTHER");
        String difficulty = normalized(request.difficulty(),"MEDIUM");
        String visibility = normalized(request.visibility(),workspace==null?"PUBLIC":"PRIVATE");
        if (workspace!=null && !visibility.equals("PRIVATE")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Workspace questions are private");
        List<String> options = request.mcqOptions()==null?List.of():request.mcqOptions();
        List<Integer> answers = request.correctOptions()==null?List.of():request.correctOptions();
        if (!List.of("CODING","MCQ").contains(type) || !List.of("EASY","MEDIUM","HARD").contains(difficulty)
            || !List.of("PUBLIC","PRIVATE").contains(visibility) || category.length()>60 || !category.matches("[A-Z0-9]+(?:-[A-Z0-9]+)*"))
            throw new IllegalArgumentException("Invalid question metadata");
        if (type.equals("CODING") && !category.equals("DSA")) throw new IllegalArgumentException("Coding questions must use DSA category");
        boolean multiple = Boolean.TRUE.equals(request.multipleCorrect());
        if (type.equals("MCQ")) {
            if (options.size()<2 || options.size()>10 || options.stream().anyMatch(option->option==null || option.isBlank() || option.length()>10000)
                || answers.isEmpty() || answers.stream().distinct().count()!=answers.size() || answers.stream().anyMatch(index->index==null || index<0 || index>=options.size())
                || (!multiple && answers.size()!=1)) throw new IllegalArgumentException("MCQ questions need 2-10 options and valid correct answers");
        } else if (!options.isEmpty() || !answers.isEmpty()) throw new IllegalArgumentException("Coding questions cannot include MCQ options");
        List<String> tags=request.topicTags()==null?List.of():request.topicTags().stream().map(tag->tag==null?"":tag.trim()).distinct().toList();
        Map<String,String> starter=request.starterCode()==null?Map.of():request.starterCode();
        String explanation=request.explanation()==null?"":request.explanation();
        int positive=request.positiveMarks()==null?100:request.positiveMarks(),negative=request.negativeMarks()==null?0:request.negativeMarks(),time=request.timeLimitMs()==null?5000:request.timeLimitMs(),memory=request.memoryLimitMiB()==null?512:request.memoryLimitMiB();
        boolean partial=Boolean.TRUE.equals(request.partialScoring());
        if(tags.size()>20||tags.stream().anyMatch(tag->tag.isBlank()||tag.length()>50)||explanation.length()>20000||positive<0||positive>100000||negative<0||negative>100000||time<100||time>15000||memory<64||memory>1024
            ||!List.of("c17-gcc","cpp20-gcc","java21","python3").containsAll(starter.keySet())||starter.values().stream().anyMatch(code->code==null||code.length()>16000)
            ||(!type.equals("MCQ")&&negative!=0)||(!type.equals("CODING")&&(!starter.isEmpty()||partial)))throw new IllegalArgumentException("Invalid question scoring or execution settings");
        return new Metadata(type,category,difficulty,visibility,options,answers.stream().sorted().toList(),multiple,tags,explanation,starter,time,memory,partial,positive,negative);
    }

    private static String normalized(String value, String fallback) {
        return value==null || value.isBlank()?fallback:value.trim().toUpperCase(Locale.ROOT);
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND,"Question unavailable");
    }
}
