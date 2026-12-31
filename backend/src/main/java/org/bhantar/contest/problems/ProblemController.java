package org.bhantar.contest.problems;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.bhantar.contest.contests.AttemptService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.bhantar.contest.problems.QuestionBankService.NewProblem;
import org.bhantar.contest.problems.QuestionBankService.NewRevision;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/v1/problems")
public class ProblemController {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final QuestionBankService questionBank;
    private final AttemptService attempts;
    public ProblemController(JdbcTemplate db, ObjectMapper json, QuestionBankService questionBank, AttemptService attempts) {
        this.db = db; this.json = json; this.questionBank = questionBank; this.attempts=attempts;
    }
    public record McqAnswer(@jakarta.validation.constraints.NotEmpty List<Integer> selectedOptions, UUID contestId, UUID problemId) {}

    @GetMapping
    public List<Map<String,Object>> list() {
        return publicList(null);
    }
    @GetMapping("/coding")
    public List<Map<String,Object>> coding() { return publicList("CODING"); }
    @GetMapping("/mcq")
    public List<Map<String,Object>> mcq() { return publicList("MCQ"); }
    @GetMapping("/repository")
    public List<Map<String,Object>> repository() { return publicList("REPOSITORY"); }
    @GetMapping("/admin")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public List<Map<String,Object>> adminList() {
        return db.queryForList("SELECT p.id,p.slug,p.status,p.question_type,p.category,p.difficulty,p.visibility,r.statement_md,r.mcq_options::text AS mcq_options,r.mcq_multiple,r.topic_tags::text AS topic_tags,r.starter_code::text AS starter_code,r.limits_json::text AS limits_json,r.positive_marks,r.negative_marks,r.partial_scoring,coalesce(t.ai_enabled,false) AS ai_enabled FROM problems p JOIN problem_revisions r ON r.id=coalesce(p.current_revision_id,(SELECT pr.id FROM problem_revisions pr WHERE pr.problem_id=p.id ORDER BY pr.revision_no DESC LIMIT 1)) LEFT JOIN repository_templates t ON t.revision_id=r.id WHERE p.workspace_id IS NULL AND p.status<>'DISABLED' ORDER BY p.catalog_order");
    }
    @GetMapping("/{id}")
    public Map<String,Object> detail(@PathVariable UUID id) {
        return db.queryForList("SELECT p.id,p.slug,r.statement_md,r.checker_type,p.question_type,p.category,p.difficulty,p.visibility,r.mcq_options::text AS mcq_options,r.mcq_multiple,r.topic_tags::text AS topic_tags,r.starter_code::text AS starter_code,r.limits_json::text AS limits_json,r.positive_marks,r.negative_marks,r.partial_scoring FROM problems p JOIN problem_revisions r ON r.id=p.current_revision_id WHERE p.id=? AND p.status='PUBLISHED' AND p.visibility='PUBLIC' AND p.workspace_id IS NULL",id)
            .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
    @GetMapping("/{type:coding|mcq|repository}/{slug}")
    public Map<String,Object> typedDetail(@PathVariable String type, @PathVariable String slug,
                                          Authentication auth) {
        String questionType=type.toUpperCase(java.util.Locale.ROOT);
        List<Map<String,Object>> matches=db.queryForList("SELECT p.id,p.slug,r.statement_md,r.checker_type,p.question_type,p.category,p.difficulty,p.visibility,r.mcq_options::text AS mcq_options,r.mcq_multiple,r.topic_tags::text AS topic_tags,r.starter_code::text AS starter_code,r.limits_json::text AS limits_json,r.positive_marks,r.negative_marks,r.partial_scoring FROM problems p JOIN problem_revisions r ON r.id=p.current_revision_id WHERE p.slug=? AND p.question_type=? AND p.status='PUBLISHED' AND p.workspace_id IS NULL AND (p.visibility='PUBLIC' OR ?)",
            slug,questionType,isAdmin(auth));
        return matches.stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
    @PostMapping("/mcq/{slug}/answer")
    @PreAuthorize("isAuthenticated()")
    @Transactional
    public Map<String,Object> answerMcq(@PathVariable String slug, @Valid @RequestBody McqAnswer request,
                                        JwtAuthenticationToken auth) throws Exception {
        UUID userId=UUID.fromString(auth.getName());
        UUID attempt=request.contestId()==null?null:attempts.requireActive(request.contestId(),userId);
        List<Map<String,Object>> questions = request.contestId()==null
            ? db.queryForList("SELECT p.id,p.visibility,r.id AS revision_id,r.mcq_options::text AS options,r.mcq_correct_options::text AS answers FROM problems p JOIN problem_revisions r ON r.id=p.current_revision_id WHERE p.slug=? AND p.question_type='MCQ' AND p.status='PUBLISHED' AND p.workspace_id IS NULL",slug)
            : db.queryForList("""
                SELECT p.id,p.visibility,r.id AS revision_id,r.mcq_options::text AS options,r.mcq_correct_options::text AS answers,cp.points,cp.negative_points,c.randomize_options,c.version,c.visibility AS contest_visibility
                FROM contests c JOIN registrations rg ON rg.contest_id=c.id AND rg.user_id=? AND rg.status='ACTIVE'
                JOIN contest_problems cp ON cp.contest_id=c.id JOIN problem_revisions r ON r.id=cp.problem_revision_id
                JOIN problems p ON p.id=r.problem_id WHERE c.id=?
                AND c.format IN ('MCQ','MIXED') AND c.status IN ('SCHEDULED','RUNNING') AND now()>=c.starts_at AND now()<c.ends_at
                AND p.slug=? AND p.question_type='MCQ' AND (?::uuid IS NULL OR p.id=?::uuid)
                """,userId,request.contestId(),slug,request.problemId(),request.problemId());
        if(questions.size()>1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Specify the assessment question ID");
        Map<String,Object> question=questions.stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (request.contestId()==null && !"PUBLIC".equals(question.get("visibility")) && !isAdmin(auth))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        List<String> options=json.readValue((String)question.get("options"),json.getTypeFactory().constructCollectionType(List.class,String.class));
        List<Integer> selected=request.selectedOptions();
        if (selected.stream().distinct().count()!=selected.size() || selected.stream().anyMatch(index->index==null||index<0 || index>=options.size()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Select valid answer options");
        if(attempt!=null&&Boolean.TRUE.equals(question.get("randomize_options"))){List<Integer> ordered=OptionOrder.permutation(attempt,(UUID)question.get("revision_id"),options.size());selected=selected.stream().map(ordered::get).toList();}
        String selectedJson=json.writeValueAsString(selected.stream().sorted().toList());
        Boolean correct=db.queryForObject("SELECT ?::jsonb = ?::jsonb",Boolean.class,selectedJson,question.get("answers"));
        if (request.contestId()!=null) {
            int points=((Number)question.get("points")).intValue();
            int negative=((Number)question.get("negative_points")).intValue();
            long contestVersion=((Number)question.get("version")).longValue();
            db.update("INSERT INTO standings(contest_id,user_id) VALUES (?,?) ON CONFLICT DO NOTHING",request.contestId(),userId);
            db.queryForObject("SELECT solved FROM standings WHERE contest_id=? AND user_id=? FOR UPDATE",Integer.class,request.contestId(),userId);
            if("PRIVATE".equals(question.get("contest_visibility"))) {
                List<Boolean> previous=db.queryForList("SELECT is_correct FROM mcq_contest_answers WHERE contest_id=? AND user_id=? AND problem_revision_id=?",Boolean.class,request.contestId(),userId,question.get("revision_id"));
                int delta=(Boolean.TRUE.equals(correct)?1:0)-(!previous.isEmpty()&&Boolean.TRUE.equals(previous.get(0))?1:0);
                int oldMarks=previous.isEmpty()?0:Boolean.TRUE.equals(previous.get(0))?points:-negative;
                int marks=(Boolean.TRUE.equals(correct)?points:-negative)-oldMarks;
                db.update("INSERT INTO mcq_contest_answers(contest_id,user_id,problem_revision_id,is_correct,selected_options) VALUES (?,?,?,?,?::jsonb) ON CONFLICT(contest_id,user_id,problem_revision_id) DO UPDATE SET selected_options=excluded.selected_options,is_correct=excluded.is_correct,submitted_at=now()",request.contestId(),userId,question.get("revision_id"),Boolean.TRUE.equals(correct),selectedJson);
                db.update("UPDATE standings SET solved=solved+?,points=points+?,computed_version=? WHERE contest_id=? AND user_id=?",delta,marks,contestVersion,request.contestId(),userId);
                return Map.of("accepted",true);
            }
            int inserted=db.update("INSERT INTO mcq_contest_answers(contest_id,user_id,problem_revision_id,is_correct,selected_options) VALUES (?,?,?,?,?::jsonb) ON CONFLICT DO NOTHING",
                request.contestId(),userId,question.get("revision_id"),Boolean.TRUE.equals(correct),selectedJson);
            int corrected=0;
            if (Boolean.TRUE.equals(correct) && inserted==0) {
                corrected=db.update("UPDATE mcq_contest_answers SET is_correct=true,selected_options=?::jsonb,submitted_at=now() WHERE contest_id=? AND user_id=? AND problem_revision_id=? AND is_correct=false",
                    selectedJson,request.contestId(),userId,question.get("revision_id"));
            }
            if (Boolean.TRUE.equals(correct) && (inserted==1 || corrected==1)) {
                db.update("UPDATE standings SET solved=solved+1,points=points+?,computed_version=? WHERE contest_id=? AND user_id=?",
                    points+(corrected==1?negative:0),contestVersion,request.contestId(),userId);
            } else if(inserted==1&&!Boolean.TRUE.equals(correct)&&negative>0)db.update("UPDATE standings SET points=points-?,computed_version=? WHERE contest_id=? AND user_id=?",negative,contestVersion,request.contestId(),userId);
        }
        return Map.of("correct",Boolean.TRUE.equals(correct));
    }
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String,Object> create(@Valid @RequestBody NewProblem request, JwtAuthenticationToken auth) throws Exception {
        return questionBank.create(request, UUID.fromString(auth.getName()), null);
    }
    @PostMapping("/{id}/revisions")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String,Object> revision(@PathVariable UUID id, @Valid @RequestBody NewRevision request) throws Exception {
        return questionBank.revision(id, request, null);
    }
    @PostMapping("/{id}/publish")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String,Object> publish(@PathVariable UUID id) {
        return questionBank.publish(id, null);
    }
    @GetMapping("/admin/{id}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String,Object> adminDetail(@PathVariable UUID id) {
        return questionBank.detail(id, null);
    }
    @PutMapping("/{id}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String,Object> edit(@PathVariable UUID id, @Valid @RequestBody NewProblem request) throws Exception {
        return questionBank.edit(id, request, null);
    }
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public void delete(@PathVariable UUID id) {
        questionBank.delete(id, null);
    }
    private List<Map<String,Object>> publicList(String type) {
        String sql="SELECT p.id,p.slug,r.statement_md,p.question_type,p.category,p.difficulty,p.visibility,r.mcq_options::text AS mcq_options,r.mcq_multiple,r.topic_tags::text AS topic_tags,r.starter_code::text AS starter_code,r.limits_json::text AS limits_json,r.positive_marks,r.negative_marks,r.partial_scoring,t.repository_name,t.environment_profile,coalesce(t.ai_enabled,false) AS ai_enabled,(SELECT count(*) FROM repository_variants v WHERE v.revision_id=r.id) AS framework_count,t.seeded_bug_count,t.estimated_minutes,jsonb_array_length(t.public_tests) AS public_test_count FROM problems p JOIN problem_revisions r ON r.id=p.current_revision_id LEFT JOIN repository_templates t ON t.revision_id=r.id WHERE p.status='PUBLISHED' AND p.visibility='PUBLIC' AND p.workspace_id IS NULL";
        return type==null ? db.queryForList(sql+" ORDER BY p.catalog_order")
            : db.queryForList(sql+" AND p.question_type=? ORDER BY p.catalog_order",type);
    }
    private static boolean isAdmin(Authentication auth) {
        return auth!=null && auth.getAuthorities().stream().map(GrantedAuthority::getAuthority)
            .anyMatch(role->role.equals("ROLE_SUPER_ADMIN"));
    }
}
