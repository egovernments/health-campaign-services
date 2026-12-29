package org.egov.campaignconnector.run;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonRawValue;

import java.util.Set;

/**
 * @param target  type and address the run belongs to
 * @param buckets cycles or periods asked for; empty = all
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Run(String id, String tenantId, String profileId, String campaignNumber, String target, Mode mode, Status status,
                  Set<String> buckets, @JsonRawValue String summary, String error, String createdBy, long createdTime,
                  long lastModifiedTime) {

    /** PREVIEW counts only. DRY_RUN also lets the target check the values. LIVE sends them. */
    public enum Mode { PREVIEW, DRY_RUN, LIVE }

    public enum Status {
        RUNNING, COMPLETED, COMPLETED_WITH_ISSUES, FAILED, UNDONE, UNDO_FAILED;

        public boolean isDone() {
            return this == COMPLETED || this == COMPLETED_WITH_ISSUES;
        }
    }

    /** SENDING is kept when a pod dies halfway, so undo still covers what may have arrived. */
    public enum ChunkStatus { PENDING, SENDING, SENT, SENT_WITH_CONFLICTS, FAILED, UNDONE }
}
