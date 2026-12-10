package zw.co.zimedis.core.pilot;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class PilotGate {
    private final JdbcClient db;
    private final boolean enforced;

    public PilotGate(JdbcClient db, Environment environment, @Value("${zimedis.pilot.enforced:true}") boolean enforced) {
        if (!enforced && environment.acceptsProfiles(Profiles.of("production"))) {
            throw new IllegalStateException("Production requires pilot enforcement");
        }
        this.db = db;
        this.enforced = enforced;
    }

    public boolean enforced() {
        return enforced;
    }

    public String directoryView() {
        return enforced ? "pilot_public_offering" : "public_discovery_offering";
    }

    public Status status() {
        return status(false);
    }

    public Status lockForChange() {
        return status(true);
    }

    private Status status(boolean lock) {
        if (!enforced && !lock) return new Status("DEVELOPMENT", true, true, true, false, true);
        return db.sql("SELECT * FROM pilot_release WHERE singleton" + (lock ? " FOR SHARE" : ""))
            .query((rs, row) -> {
                String phase = rs.getString("phase");
                boolean ready = rs.getBoolean("booking_enabled");
                boolean visible = phase.equals("PREVIEW") || phase.equals("OPEN");
                boolean open = phase.equals("OPEN");
                return new Status(phase, visible, open && ready, visible && rs.getBoolean("maps_enabled"),
                    !phase.equals("PAUSED") && rs.getBoolean("onboarding_enabled"),
                    open && rs.getBoolean("messaging_enabled") && rs.getInt("messages_per_day") > 0);
            }).single();
    }

    public boolean reserveMessage() {
        if (!enforced) return true;
        // The worker holds a shared release-row lock while recording a claim.
        return db.sql("""
            INSERT INTO pilot_message_budget(local_day, attempts)
            SELECT (clock_timestamp() AT TIME ZONE 'Africa/Harare')::date, 1 FROM pilot_release
            WHERE phase = 'OPEN' AND messaging_enabled AND messages_per_day > 0
            ON CONFLICT (local_day) DO UPDATE SET attempts = pilot_message_budget.attempts + 1
                WHERE pilot_message_budget.attempts < (SELECT messages_per_day FROM pilot_release WHERE singleton)
            """).update() == 1;
    }

    public record Status(String phase, boolean directory, boolean booking, boolean maps, boolean onboarding, boolean messaging) {}
}
