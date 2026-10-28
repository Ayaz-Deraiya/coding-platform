package org.bhantar.contest.problems;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/api/v1/problems")
public class ProblemController {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    public ProblemController(JdbcTemplate db, ObjectMapper json) { this.db = db; this.json = json; }
    public record NewProblem(@NotBlank @Size(max=160) String slug, @NotBlank String statementMd,
                             String questionType, String category, String difficulty, String visibility,
                             List<String> mcqOptions, List<Integer> correctOptions, Boolean multipleCorrect) {}
    public record NewRevision(@NotBlank String statementMd, UUID bundleId) {}
    public record McqAnswer(@jakarta.validation.constraints.NotEmpty List<Integer> selectedOptions, UUID contestId) {}

    @GetMapping
    public List<Map<String,Object>> list() {
        return publicList(null);
    }
    @GetMapping("/coding")
    public List<Map<String,Object>> coding() { return publicList("CODING"); }
    @GetMapping("/mcq")
    public List<Map<String,Object>> mcq() { return publicList("MCQ"); }
    @GetMapping("/admin")
    @PreAuthorize("hasAnyRole('AUTHOR','CONTEST_ADMIN','PLATFORM_ADMIN')")
    public List<Map<String,Object>> adminList() {
        return db.queryForList("SELECT p.id,p.slug,p.status,p.question_type,p.category,p.difficulty,p.visibility,r.statement_md,r.mcq_options::text AS mcq_options,r.mcq_multiple FROM problems p JOIN problem_revisions r ON r.id=coalesce(p.current_revision_id,(SELECT pr.id FROM problem_revisions pr WHERE pr.problem_id=p.id ORDER BY pr.revision_no DESC LIMIT 1)) ORDER BY p.catalog_order");
    }
    @GetMapping("/{id}")
    public Map<String,Object> detail(@PathVariable UUID id) {
        return db.queryForList("SELECT p.id,p.slug,r.statement_md,r.checker_type,p.question_type,p.category,p.difficulty,p.visibility,r.mcq_options::text AS mcq_options FROM problems p JOIN problem_revisions r ON r.id=p.current_revision_id WHERE p.id=? AND p.status='PUBLISHED' AND p.visibility='PUBLIC'",id)
            .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
    @GetMapping("/{type:coding|mcq}/{slug}")
    public Map<String,Object> typedDetail(@PathVariable String type, @PathVariable String slug,
                                          Authentication auth) {
        String questionType=type.equals("mcq") ? "MCQ" : "CODING";
        List<Map<String,Object>> matches=db.queryForList("SELECT p.id,p.slug,r.statement_md,r.checker_type,p.question_type,p.category,p.difficulty,p.visibility,r.mcq_options::text AS mcq_options,r.mcq_multiple FROM problems p JOIN problem_revisions r ON r.id=p.current_revision_id WHERE p.slug=? AND p.question_type=? AND p.status='PUBLISHED' AND (p.visibility='PUBLIC' OR ?)",
            slug,questionType,isAdmin(auth));
        return matches.stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
    @PostMapping("/mcq/{slug}/answer")
    @PreAuthorize("isAuthenticated()")
    @Transactional
    public Map<String,Object> answerMcq(@PathVariable String slug, @Valid @RequestBody McqAnswer request,
                                        JwtAuthenticationToken auth) throws Exception {
        List<Map<String,Object>> questions=db.queryForList("SELECT p.id,p.visibility,r.id AS revision_id,r.mcq_options::text AS options,r.mcq_correct_options::text AS answers FROM problems p JOIN problem_revisions r ON r.id=p.current_revision_id WHERE p.slug=? AND p.question_type='MCQ' AND p.status='PUBLISHED'",slug);
        Map<String,Object> question=questions.stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!"PUBLIC".equals(question.get("visibility")) && !isAdmin(auth))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        List<String> options=json.readValue((String)question.get("options"),json.getTypeFactory().constructCollectionType(List.class,String.class));
        List<Integer> selected=request.selectedOptions();
        if (selected.stream().distinct().count()!=selected.size() || selected.stream().anyMatch(index->index<0 || index>=options.size()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Select valid answer options");
        String selectedJson=json.writeValueAsString(selected.stream().sorted().toList());
        Boolean correct=db.queryForObject("SELECT ?::jsonb = ?::jsonb",Boolean.class,selectedJson,question.get("answers"));
        if (request.contestId()!=null) {
            UUID userId=UUID.fromString(auth.getName());
            List<Map<String,Object>> assigned=db.queryForList(
                "SELECT cp.points,c.version FROM contests c JOIN registrations rg ON rg.contest_id=c.id AND rg.user_id=? AND rg.status='ACTIVE' JOIN contest_problems cp ON cp.contest_id=c.id JOIN problem_revisions pr ON pr.id=cp.problem_revision_id JOIN problems p ON p.id=pr.problem_id WHERE c.id=? AND c.format IN ('MCQ','MIXED') AND c.status IN ('SCHEDULED','RUNNING') AND now()>=c.starts_at AND now()<c.ends_at AND p.id=? AND pr.id=?",
                userId,request.contestId(),question.get("id"),question.get("revision_id"));
            if (assigned.isEmpty())
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,"MCQ is not available in this contest");
            int points=((Number)assigned.get(0).get("points")).intValue();
            long contestVersion=((Number)assigned.get(0).get("version")).longValue();
            int inserted=db.update("INSERT INTO mcq_contest_answers(contest_id,user_id,problem_revision_id,is_correct,selected_options) VALUES (?,?,?,?,?::jsonb) ON CONFLICT DO NOTHING",
                request.contestId(),userId,question.get("revision_id"),Boolean.TRUE.equals(correct),selectedJson);
            int corrected=0;
            if (Boolean.TRUE.equals(correct) && inserted==0) {
                corrected=db.update("UPDATE mcq_contest_answers SET is_correct=true,selected_options=?::jsonb,submitted_at=now() WHERE contest_id=? AND user_id=? AND problem_revision_id=? AND is_correct=false",
                    selectedJson,request.contestId(),userId,question.get("revision_id"));
            }
            if (Boolean.TRUE.equals(correct) && (inserted==1 || corrected==1)) {
                db.update("INSERT INTO standings(contest_id,user_id) VALUES (?,?) ON CONFLICT DO NOTHING",request.contestId(),userId);
                db.update("UPDATE standings SET solved=solved+1,points=points+?,computed_version=? WHERE contest_id=? AND user_id=?",
                    points,contestVersion,request.contestId(),userId);
            }
        }
        return Map.of("correct",Boolean.TRUE.equals(correct));
    }
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('AUTHOR','PLATFORM_ADMIN')")
    @Transactional
    public Map<String,Object> create(@Valid @RequestBody NewProblem request, JwtAuthenticationToken auth) throws Exception {
        if (!request.slug().matches("[a-z0-9]+(?:-[a-z0-9]+)*")) throw new IllegalArgumentException("Invalid slug");
        String type=request.questionType()==null ? "CODING" : request.questionType().toUpperCase(java.util.Locale.ROOT);
        String category=request.category()==null || request.category().isBlank() ? (type.equals("CODING") ? "DSA" : "OTHER") : request.category().trim().toUpperCase(java.util.Locale.ROOT);
        String difficulty=request.difficulty()==null || request.difficulty().isBlank() ? "MEDIUM" : request.difficulty().toUpperCase(java.util.Locale.ROOT);
        String visibility=request.visibility()==null || request.visibility().isBlank() ? "PUBLIC" : request.visibility().toUpperCase(java.util.Locale.ROOT);
        List<String> options=request.mcqOptions()==null ? List.of() : request.mcqOptions();
        List<Integer> answers=request.correctOptions()==null ? List.of() : request.correctOptions();
        if (!List.of("CODING","MCQ").contains(type) || !List.of("EASY","MEDIUM","HARD").contains(difficulty)
            || !List.of("PUBLIC","PRIVATE").contains(visibility) || !category.matches("[A-Z0-9]+(?:-[A-Z0-9]+)*"))
            throw new IllegalArgumentException("Invalid question metadata");
        if (type.equals("CODING") && !category.equals("DSA")) throw new IllegalArgumentException("Coding questions must use the DSA category");
        if (type.equals("MCQ") && (options.size()<2 || options.size()>10 || options.stream().anyMatch(option->option==null || option.isBlank())
            || answers.isEmpty() || answers.stream().distinct().count()!=answers.size() || answers.stream().anyMatch(index->index==null || index<0 || index>=options.size())
            || (!Boolean.TRUE.equals(request.multipleCorrect()) && answers.size()!=1)))
            throw new IllegalArgumentException("MCQ questions need 2-10 options and at least one valid correct answer");
        UUID id = UUID.randomUUID(), revision = UUID.randomUUID();
        UUID owner = UUID.fromString(auth.getName());
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(request.statementMd().getBytes(StandardCharsets.UTF_8)));
        db.update("INSERT INTO problems(id,owner_id,slug,question_type,category,difficulty,visibility) VALUES (?,?,?,?,?,?,?)",
            id,owner,request.slug(),type,category,difficulty,visibility);
        db.update("INSERT INTO problem_revisions(id,problem_id,revision_no,statement_md,limits_json,checker_type,immutable_hash,mcq_options,mcq_correct_options,mcq_multiple) VALUES (?,?,?,?, '{}'::jsonb,'EXACT', ?,?::jsonb,?::jsonb,?)",
            revision,id,1,request.statementMd(),hash,json.writeValueAsString(options),json.writeValueAsString(answers.stream().sorted().toList()),Boolean.TRUE.equals(request.multipleCorrect()));
        return Map.of("id",id,"revisionId",revision,"status","DRAFT");
    }
    @PostMapping("/{id}/revisions")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('AUTHOR','PLATFORM_ADMIN')")
    @Transactional
    public Map<String,Object> revision(@PathVariable UUID id, @Valid @RequestBody NewRevision request,
                                       JwtAuthenticationToken auth) throws Exception {
        UUID owner = db.queryForList("SELECT owner_id FROM problems WHERE id=? AND status='DRAFT' FOR UPDATE",UUID.class,id)
            .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!owner.toString().equals(auth.getName()) && !auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_PLATFORM_ADMIN")))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if (request.bundleId() != null && db.queryForObject("SELECT count(*) FROM test_bundles WHERE id=?",Integer.class,request.bundleId()) == 0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Unknown bundle");
        int number = db.queryForObject("SELECT coalesce(max(revision_no),0)+1 FROM problem_revisions WHERE problem_id=?",Integer.class,id);
        UUID revision = UUID.randomUUID();
        String content = request.statementMd() + "\n" + request.bundleId();
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        db.update("INSERT INTO problem_revisions(id,problem_id,revision_no,statement_md,limits_json,checker_type,bundle_id,immutable_hash) VALUES (?,?,?,?, '{}'::jsonb,'EXACT',?,?)",
            revision,id,number,request.statementMd(),request.bundleId(),hash);
        return Map.of("revisionId",revision,"revisionNo",number);
    }
    @PostMapping("/{id}/publish")
    @PreAuthorize("hasAnyRole('AUTHOR','PLATFORM_ADMIN')")
    @Transactional
    public Map<String,Object> publish(@PathVariable UUID id, JwtAuthenticationToken auth) {
        UUID owner = db.queryForList("SELECT owner_id FROM problems WHERE id=? AND status='DRAFT' FOR UPDATE",UUID.class,id)
            .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!owner.toString().equals(auth.getName()) && !auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_PLATFORM_ADMIN")))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        String type=db.queryForObject("SELECT question_type FROM problems WHERE id=?",String.class,id);
        String query=type.equals("MCQ")
            ? "SELECT id FROM problem_revisions WHERE problem_id=? AND mcq_correct_options<>'[]'::jsonb AND revision_no=(SELECT max(revision_no) FROM problem_revisions WHERE problem_id=?)"
            : "SELECT id FROM problem_revisions WHERE problem_id=? AND bundle_id IS NOT NULL AND revision_no=(SELECT max(revision_no) FROM problem_revisions WHERE problem_id=?)";
        UUID revision = db.queryForList(query,UUID.class,id,id)
            .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,"Attach a test bundle first"));
        db.update("UPDATE problems SET status='PUBLISHED',current_revision_id=? WHERE id=?",revision,id);
        return Map.of("status","PUBLISHED","revisionId",revision);
    }
    private List<Map<String,Object>> publicList(String type) {
        String sql="SELECT p.id,p.slug,r.statement_md,p.question_type,p.category,p.difficulty,p.visibility,r.mcq_options::text AS mcq_options,r.mcq_multiple FROM problems p JOIN problem_revisions r ON r.id=p.current_revision_id WHERE p.status='PUBLISHED' AND p.visibility='PUBLIC'";
        String fields=sql.replace("r.mcq_options::text AS mcq_options","r.mcq_options::text AS mcq_options,r.mcq_multiple");
        return type==null ? db.queryForList(fields+" ORDER BY p.catalog_order")
            : db.queryForList(fields+" AND p.question_type=? ORDER BY p.catalog_order",type);
    }
    private static boolean isAdmin(Authentication auth) {
        return auth!=null && auth.getAuthorities().stream().map(GrantedAuthority::getAuthority)
            .anyMatch(role->role.equals("ROLE_PLATFORM_ADMIN") || role.equals("ROLE_AUTHOR"));
    }
}
