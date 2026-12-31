package org.bhantar.contest.proctoring;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class ProctoringRetention {
    private final JdbcTemplate db;private final EvidenceStore store;
    public ProctoringRetention(JdbcTemplate db,EvidenceStore store){this.db=db;this.store=store;}
    @Scheduled(fixedDelay=60000)
    public void cleanup(){
        db.update("UPDATE proctoring_sessions s SET closed_at=now() FROM contest_attempts a WHERE s.attempt_id=a.id AND s.closed_at IS NULL AND (a.status<>'ACTIVE' OR s.expires_at<=now())");
        for(var row:db.queryForList("SELECT id,storage_key FROM proctoring_photos WHERE expires_at<=now() ORDER BY expires_at LIMIT 100"))try{
            UUID id=(UUID)row.get("id");store.delete((String)row.get("storage_key"));
            if(db.update("DELETE FROM proctoring_photos WHERE id=? AND expires_at<=now()",id)==1)db.update("INSERT INTO audit_events(id,action,target_type,target_id,metadata_json) VALUES (?,'PHOTO_RETENTION_DELETED','photo',?,'{}')",UUID.randomUUID(),id);
        }catch(Exception ex){System.err.println("Evidence retention deletion failed for expired object");}
    }
}
