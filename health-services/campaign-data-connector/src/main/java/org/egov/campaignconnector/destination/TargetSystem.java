package org.egov.campaignconnector.destination;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * An outside system that receives the totals, opened with one campaign's address and login. Everything before sending is the
 * same for all of them; a new kind of system needs only this and a {@link TargetFactory}.
 */
public interface TargetSystem {

    /** The value the way this system wants it. */
    Map<String, Object> payload(PlacedValue value);

    /** What this system uses to tell two values apart: with the same place, the second would overwrite the first. */
    String place(PlacedValue value);

    /** Lets the system check the values without saving them. A system that can't do that returns {@link SendResult#NOTHING}. */
    SendResult testSend(List<TargetValue> values);

    /** Saves the values. Sending the same ones again must change nothing, because a retry does exactly that. */
    SendResult send(List<TargetValue> values);

    default boolean canUndo() {
        return true;
    }

    /** Removes the values. */
    SendResult undo(List<TargetValue> values);

    /** Reads back what the system holds now for these values. Empty = this system can't be read. */
    Optional<Comparison> compare(List<TargetValue> sent);

    /** Tries the connection and login, and says who and what answered. */
    Map<String, String> check();
}
