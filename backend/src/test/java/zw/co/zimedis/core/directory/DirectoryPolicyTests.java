package zw.co.zimedis.core.directory;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static zw.co.zimedis.core.directory.DirectoryPolicy.*;

class DirectoryPolicyTests {
    @Test void suspendedOrClosedEntitiesAreNeverBookable() {
        assertTrue(bookable(Status.ACTIVE, Status.ACTIVE, true));
        assertFalse(bookable(Status.SUSPENDED, Status.ACTIVE, true));
        assertFalse(bookable(Status.ACTIVE, Status.CLOSED, true));
        assertFalse(bookable(Status.ACTIVE, Status.ACTIVE, false));
    }

    @Test void freshnessUsesCalendarMonthsAndDisclosesUnknown() {
        Instant verified = Instant.parse("2026-01-31T12:00:00Z");
        assertEquals(Freshness.CURRENT, freshness(DataKind.PRICE, verified, Instant.parse("2026-02-28T11:59:59Z")));
        assertEquals(Freshness.STALE, freshness(DataKind.PRICE, verified, Instant.parse("2026-02-28T12:00:00Z")));
        assertEquals(Freshness.CURRENT, freshness(DataKind.CONTACT, verified, Instant.parse("2026-03-01T00:00:00Z")));
        assertEquals(Freshness.UNKNOWN, freshness(DataKind.AID, null, verified));
        assertEquals(Freshness.UNKNOWN, freshness(DataKind.AID, verified, Instant.parse("2026-01-01T00:00:00Z")));
    }
}
