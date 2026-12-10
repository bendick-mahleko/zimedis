package zw.co.zimedis.core.acquisition;

import java.util.List;
import java.util.Objects;

/** Rules applied before a reviewed import can advance. Persistence and access checks are separate. */
public final class ImportReview {
    private ImportReview() {}

    public enum BatchStatus { STAGED, REVIEW, APPROVED, PUBLISHED, ROLLED_BACK, REJECTED }
    public enum RecordStatus { PENDING, INVALID, CONFLICT, APPROVED, REJECTED }

    public static BatchStatus approve(boolean sourceApproved, BatchStatus current, List<RecordStatus> records) {
        Objects.requireNonNull(current);
        Objects.requireNonNull(records);
        if (!sourceApproved) throw new IllegalStateException("Source permission is required");
        if (current != BatchStatus.REVIEW) throw new IllegalStateException("Batch must be in review");
        if (records.isEmpty() || records.stream().anyMatch(s -> s != RecordStatus.APPROVED && s != RecordStatus.REJECTED)) {
            throw new IllegalStateException("Every record must have a review decision");
        }
        if (records.stream().noneMatch(s -> s == RecordStatus.APPROVED)) {
            throw new IllegalStateException("At least one record must be approved");
        }
        return BatchStatus.APPROVED;
    }

    public static BatchStatus publish(boolean sourceApproved, BatchStatus current) {
        if (!sourceApproved || current != BatchStatus.APPROVED) throw new IllegalStateException("Approved source and batch required");
        return BatchStatus.PUBLISHED;
    }

    public static BatchStatus rollback(BatchStatus current) {
        if (current != BatchStatus.PUBLISHED) throw new IllegalStateException("Only published batches can be rolled back");
        return BatchStatus.ROLLED_BACK;
    }
}
