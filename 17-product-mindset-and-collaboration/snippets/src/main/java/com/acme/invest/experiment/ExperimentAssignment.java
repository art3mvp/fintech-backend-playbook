package com.acme.invest.experiment;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Deterministic variant assignment: the same account always gets the same variant for the same
 * experiment, on any instance, device or day, with no state to store. Including the experiment key
 * in the hash makes assignments independent between experiments (an account in "control" of one
 * experiment is not systematically in "control" of every other).
 *
 * SHA-256 is used for its uniform distribution and stability across JVMs and languages (the data
 * team can recompute buckets in SQL/Python to audit assignment). It is not used for security here.
 */
public final class ExperimentAssignment {

    private ExperimentAssignment() { }

    /** Returns a bucket in [0, 100). */
    static int bucket(String experimentKey, String accountId) {
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256"); // not thread-safe: one per call
            byte[] digest = sha256.digest((experimentKey + ":" + accountId).getBytes(StandardCharsets.UTF_8));
            long firstEightBytes = ByteBuffer.wrap(digest, 0, Long.BYTES).getLong();
            return (int) Long.remainderUnsigned(firstEightBytes, 100); // unsigned avoids negative buckets
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is mandatory in every JDK", e);
        }
    }

    public static String assign(Experiment experiment, String accountId) {
        int bucket = bucket(experiment.key(), accountId);
        int upperBound = 0;
        // A loop reads better than a stream here: we walk cumulative ranges and stop at the first match.
        for (Experiment.Variant variant : experiment.variants()) {
            upperBound += variant.weightPercent();
            if (bucket < upperBound) {
                return variant.name();
            }
        }
        throw new IllegalStateException("weights sum to 100, unreachable");
    }
}
