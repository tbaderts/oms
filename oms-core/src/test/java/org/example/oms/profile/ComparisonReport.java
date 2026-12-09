package org.example.oms.profile;

import java.time.Instant;

/**
 * The concurrency-1 and concurrency-8 profiles compared (SPEC-0116 AC-3): for each path the
 * concurrency-8 verdict names, whether its self time grows with concurrency or stays flat.
 *
 * @param createdAt when the comparison was made
 * @param c1Profile file name of the concurrency-1 profile's {@code .json}
 * @param c1Label that profile's load-run label
 * @param c1Commit the commit that profile's load run measured
 * @param c8Profile file name of the concurrency-8 profile's {@code .json}
 * @param c8Label that profile's load-run label
 * @param c8Commit the commit that profile's load run measured
 * @param comparison the growth of each named path
 */
public record ComparisonReport(
        Instant createdAt,
        String c1Profile,
        String c1Label,
        String c1Commit,
        String c8Profile,
        String c8Label,
        String c8Commit,
        CreatePathProfile.Comparison comparison) {

    public static ComparisonReport of(ProfileReport c1, String c1File, ProfileReport c8, String c8File, Instant createdAt) {
        return new ComparisonReport(createdAt, c1File, c1.label(), commit(c1), c8File, c8.label(), commit(c8),
                CreatePathProfile.compare(c1.profile(), c8.profile()));
    }

    private static String commit(ProfileReport report) {
        return report.provenance() == null ? null : report.provenance().gitSha();
    }
}
