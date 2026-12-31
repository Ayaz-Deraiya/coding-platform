package org.bhantar.contest.tenancy;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.bhantar.contest.shared.OnlineJudgeMail;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class SubscriptionNotificationService {
    private static final Logger LOG=LoggerFactory.getLogger(SubscriptionNotificationService.class);
    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final JavaMailSender mail;
    private final String from;

    public SubscriptionNotificationService(JdbcTemplate db,TransactionTemplate transactions,
        ObjectProvider<JavaMailSender> mail,@Value("${SUBSCRIPTION_NOTIFICATION_FROM:${INVITATION_FROM:}}") String from) {
        this.db=db;
        this.transactions=transactions;
        this.mail=mail.getIfAvailable();
        this.from=OnlineJudgeMail.sender(from);
    }

    @Scheduled(cron="0 5 9 * * *",zone="Asia/Kolkata")
    public void scheduleDueNotifications() {
        db.update("""
            UPDATE subscription_notifications n SET delivered_at=now(),delivery_error='Superseded by subscription renewal'
            FROM workspace_subscriptions s
            WHERE n.subscription_id=s.id AND n.delivered_at IS NULL
              AND s.expires_at IS NOT NULL
              AND n.scheduled_for<>(s.expires_at AT TIME ZONE 'Asia/Kolkata')::date
            """);
        db.update("""
            INSERT INTO subscription_notifications(id,subscription_id,days_before,scheduled_for)
            SELECT gen_random_uuid(),s.id,d.days,(s.expires_at AT TIME ZONE 'Asia/Kolkata')::date
            FROM workspace_subscriptions s CROSS JOIN (VALUES (7),(3),(1),(0)) AS d(days)
            WHERE s.status IN ('ACTIVE','TRIAL','EXPIRED') AND s.expires_at IS NOT NULL
              AND ((s.expires_at AT TIME ZONE 'Asia/Kolkata')::date-?::date)=d.days
            ON CONFLICT(subscription_id,days_before,scheduled_for) DO NOTHING
            """,LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")));
    }

    @Scheduled(fixedDelay=60000)
    public void deliver() {
        if(mail==null||from.isBlank()) {
            db.update("""
                UPDATE subscription_notifications SET delivery_error='Subscription email is not configured',
                    next_attempt_at=now()+interval '1 day'
                WHERE delivered_at IS NULL AND next_attempt_at<=now()
                """);
            return;
        }
        transactions.executeWithoutResult(status->{
            List<Map<String,Object>> pending=db.queryForList("""
                SELECT n.id,n.days_before,n.scheduled_for,u.email,u.handle,p.display_name,s.expires_at
                FROM subscription_notifications n
                JOIN workspace_subscriptions s ON s.id=n.subscription_id
                JOIN contest_maker_workspaces w ON w.id=s.workspace_id
                JOIN users u ON u.id=w.owner_id JOIN subscription_plans p ON p.plan_key=s.plan_key
                WHERE n.delivered_at IS NULL AND n.next_attempt_at<=now()
                  AND s.status IN ('ACTIVE','TRIAL','EXPIRED')
                  AND (s.expires_at AT TIME ZONE 'Asia/Kolkata')::date=n.scheduled_for
                ORDER BY n.scheduled_for,n.id LIMIT 1 FOR UPDATE OF n SKIP LOCKED
                """);
            if(pending.isEmpty())return;
            Map<String,Object> row=pending.getFirst();
            try {
                SimpleMailMessage message=new SimpleMailMessage();
                message.setFrom(from);
                message.setTo((String)row.get("email"));
                int days=((Number)row.get("days_before")).intValue();
                message.setSubject(days==0?"Online Judge subscription expires today":"Online Judge subscription expires in "+days+" days");
                message.setText("Hello "+row.get("handle")+",\n\nYour "+row.get("display_name")+" subscription expires on "
                    +row.get("scheduled_for")+". Please contact our business team to renew or upgrade your subscription.\n\n"
                    +"Email: onlinejudgebusiness@gmail.com\nPhone: +91 9099046674\n\n"
                    +"Your existing data will remain available for historical access.\n\nThe Online Judge team");
                mail.send(message);
                db.update("UPDATE subscription_notifications SET delivered_at=now(),delivery_error=NULL WHERE id=?",row.get("id"));
            } catch(Exception error) {
                int attempts=db.queryForObject("SELECT attempts FROM subscription_notifications WHERE id=?",Integer.class,row.get("id"))+1;
                int retry=Math.min(86400,60*(1<<Math.min(attempts,10)));
                db.update("""
                    UPDATE subscription_notifications SET attempts=?,delivery_error=?,next_attempt_at=now()+make_interval(secs=>?)
                    WHERE id=?
                    """,attempts,error.getMessage()==null?error.getClass().getSimpleName():error.getMessage(),retry,row.get("id"));
                LOG.error("Unable to deliver subscription expiration notification {}",row.get("id"),error);
            }
        });
    }
}
