package zw.co.zimedis.core.directory;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Objects;

/** Display and booking rules; callers must separately enforce source permissions and authorization. */
public final class DirectoryPolicy {
    private DirectoryPolicy() {}

    public enum Status { DRAFT, ACTIVE, SUSPENDED, INACTIVE, CLOSED }
    public enum Freshness { CURRENT, STALE, UNKNOWN }
    public enum DataKind { REGISTRATION, PRICE, AID, HOURS, CONTACT }

    public static boolean bookable(Status practitioner, Status facility, boolean offeringActive) {
        return practitioner == Status.ACTIVE && facility == Status.ACTIVE && offeringActive;
    }

    public static Freshness freshness(DataKind kind, Instant verifiedAt, Instant now) {
        Objects.requireNonNull(kind);
        Objects.requireNonNull(now);
        if (verifiedAt == null || verifiedAt.isAfter(now)) return Freshness.UNKNOWN;
        long months = kind == DataKind.CONTACT ? 3 : 1;
        Instant expires = verifiedAt.atZone(ZoneOffset.UTC).plusMonths(months).toInstant();
        return now.isBefore(expires) ? Freshness.CURRENT : Freshness.STALE;
    }
}
