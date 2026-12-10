package zw.co.zimedis.core.acquisition;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static zw.co.zimedis.core.acquisition.ImportReview.*;

class ImportReviewTests {
    @Test void approvedSourceAndReviewedRecordsAreRequired() {
        assertThrows(IllegalStateException.class, () -> approve(false, BatchStatus.REVIEW, List.of(RecordStatus.APPROVED)));
        assertThrows(IllegalStateException.class, () -> approve(true, BatchStatus.REVIEW, List.of(RecordStatus.APPROVED, RecordStatus.CONFLICT)));
        assertThrows(IllegalStateException.class, () -> approve(true, BatchStatus.REVIEW, List.of(RecordStatus.REJECTED)));
        assertEquals(BatchStatus.APPROVED, approve(true, BatchStatus.REVIEW, List.of(RecordStatus.APPROVED, RecordStatus.REJECTED)));
    }

    @Test void publicationAndRollbackFollowSequence() {
        assertThrows(IllegalStateException.class, () -> publish(false, BatchStatus.APPROVED));
        assertThrows(IllegalStateException.class, () -> publish(true, BatchStatus.REVIEW));
        assertEquals(BatchStatus.PUBLISHED, publish(true, BatchStatus.APPROVED));
        assertEquals(BatchStatus.ROLLED_BACK, rollback(BatchStatus.PUBLISHED));
        assertThrows(IllegalStateException.class, () -> rollback(BatchStatus.APPROVED));
    }
}
