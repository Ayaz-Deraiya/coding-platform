package org.bhantar.contest.problems;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class CodingTestLimitMigration implements ApplicationRunner {
    private final JdbcTemplate db;
    private final TestBundleService bundles;
    private final TransactionTemplate transactions;

    public CodingTestLimitMigration(JdbcTemplate db,TestBundleService bundles,TransactionTemplate transactions){
        this.db=db;this.bundles=bundles;this.transactions=transactions;
    }

    @Override public void run(ApplicationArguments args){
        for(UUID problem:db.queryForList("SELECT id FROM problems WHERE question_type='CODING' AND status IN ('DRAFT','PUBLISHED') ORDER BY id",UUID.class)){
            transactions.executeWithoutResult(status->{
                try{limitCurrentRevision(problem);}catch(Exception ex){throw new IllegalStateException("Unable to apply the 15-case limit to coding question "+problem,ex);}
            });
        }
    }

    private void limitCurrentRevision(UUID problem)throws Exception{
        var rows=db.queryForList("""
            SELECT p.workspace_id,p.status,r.id AS revision_id,r.bundle_id,r.immutable_hash
            FROM problems p JOIN problem_revisions r ON r.id=coalesce(p.current_revision_id,
              (SELECT id FROM problem_revisions WHERE problem_id=p.id ORDER BY revision_no DESC LIMIT 1))
            WHERE p.id=? AND p.question_type='CODING' AND p.status IN ('DRAFT','PUBLISHED') AND r.bundle_id IS NOT NULL FOR UPDATE OF p
            """,problem);
        if(rows.isEmpty())return;
        var row=rows.getFirst();UUID originalBundle=(UUID)row.get("bundle_id"),originalRevision=(UUID)row.get("revision_id"),workspace=(UUID)row.get("workspace_id");
        UUID reducedBundle=bundles.limitedCodingBundle(originalBundle,workspace);
        if(reducedBundle.equals(originalBundle))return;
        UUID revision=UUID.randomUUID();
        int number=db.queryForObject("SELECT max(revision_no)+1 FROM problem_revisions WHERE problem_id=?",Integer.class,problem);
        String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((row.get("immutable_hash")+":"+reducedBundle).getBytes(StandardCharsets.UTF_8)));
        db.update("""
            INSERT INTO problem_revisions(id,problem_id,revision_no,statement_md,limits_json,checker_type,bundle_id,immutable_hash,
              mcq_options,mcq_correct_options,mcq_multiple,question_metadata,topic_tags,explanation,starter_code,positive_marks,negative_marks,partial_scoring,advanced_evaluation)
            SELECT ?,problem_id,?,statement_md,limits_json,checker_type,?,?,mcq_options,mcq_correct_options,mcq_multiple,
              question_metadata,topic_tags,explanation,starter_code,positive_marks,negative_marks,partial_scoring,advanced_evaluation
            FROM problem_revisions WHERE id=?
            """,revision,number,reducedBundle,hash,originalRevision);
        if("PUBLISHED".equals(row.get("status")))db.update("UPDATE problems SET current_revision_id=? WHERE id=?",revision,problem);
        db.update("UPDATE contest_problems cp SET problem_revision_id=? FROM contests c WHERE cp.contest_id=c.id AND c.status='DRAFT' AND cp.problem_revision_id=?",revision,originalRevision);
    }
}
