package com.bms.processing.service.protocol;

import com.bms.processing.entity.ProtocolRequirementEntity;
import com.bms.processing.entity.ProtocolRuleEntity;
import com.bms.processing.model.ProtocolAttribute;
import com.bms.processing.model.RequirementSeverity;
import com.bms.processing.model.ValidationEvidence;
import com.bms.processing.model.ValidationResult;
import com.bms.processing.service.discovery.SeriesData;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/**
 * Compares the series an archive reported with a protocol rule. Pure: no database, no clock, no network.
 *
 * <p>What a result means, and what it does not:
 * <ul>
 *   <li>A requirement is <b>MET</b> when enough series carry a matching attribute value, <b>NOT_MET</b> when the
 *       archive reported the attribute for every series and too few (or too many) matched, and <b>INDETERMINATE</b>
 *       when it did not report the attribute at all, or reported it for only some series and the rest could account for
 *       the shortfall. Missing data is never turned into a failure or into a pass.</li>
 *   <li>The result is FAIL if a blocking requirement is NOT_MET, else UNKNOWN if a blocking one is INDETERMINATE (or there
 *       is no series data), else WARNING for advisory problems, a series count outside the rule's bounds or unexpected
 *       series, else PASS. PASS means "the required series were detected"; the evidence level says how.</li>
 *   <li>Nothing here inspects pixel data or acquisition parameters, so no result claims clinical protocol compliance.</li>
 * </ul>
 */
public final class ProtocolEvaluator {

    public enum Status {
        MET, NOT_MET, INDETERMINATE
    }

    public record RequirementFinding(
            Long requirementId,
            String name,
            ProtocolAttribute attribute,
            String pattern,
            int minCount,
            Integer maxCount,
            RequirementSeverity severity,
            Status status,
            int matched,
            List<String> matchedSeries,
            String note
    ) {
    }

    public record Evaluation(
            ValidationResult result,
            ValidationEvidence evidence,
            List<RequirementFinding> requirements,
            List<String> unexpectedSeries,
            List<String> notes,
            int seriesCount
    ) {
    }

    private ProtocolEvaluator() {
    }

    public static Evaluation evaluate(ProtocolRuleEntity rule, List<ProtocolRequirementEntity> requirements, List<SeriesData> series) {
        List<String> notes = new ArrayList<>();

        if (series == null || series.isEmpty()) {
            notes.add("The archive reported no series for this study, so nothing can be compared.");

            return new Evaluation(ValidationResult.UNKNOWN, ValidationEvidence.NONE, List.of(), List.of(), notes, 0);
        }

        List<RequirementFinding> findings = new ArrayList<>();

        for (ProtocolRequirementEntity requirement : requirements) {
            findings.add(judge(requirement, series));
        }

        ValidationResult result = ValidationResult.PASS;

        for (RequirementFinding f : findings) {
            boolean blocking = f.severity() == RequirementSeverity.BLOCKING;

            result = ValidationResult.worst(result, switch (f.status()) {
                case MET -> ValidationResult.PASS;
                case NOT_MET -> blocking ? ValidationResult.FAIL : ValidationResult.WARNING;
                case INDETERMINATE -> blocking ? ValidationResult.UNKNOWN : ValidationResult.WARNING;
            });
        }

        if (requirements.isEmpty() && rule.getMinSeries() == null && rule.getMaxSeries() == null) {
            notes.add("The rule has no requirements and no series bounds, so there is nothing to check.");
            result = ValidationResult.worst(result, ValidationResult.UNKNOWN);
        }

        if (rule.getMinSeries() != null && series.size() < rule.getMinSeries()) {
            notes.add("The study has " + series.size() + " series; the rule expects at least " + rule.getMinSeries() + ".");
            result = ValidationResult.worst(result, ValidationResult.WARNING);
        }

        if (rule.getMaxSeries() != null && series.size() > rule.getMaxSeries()) {
            notes.add("The study has " + series.size() + " series; the rule expects at most " + rule.getMaxSeries() + ".");
            result = ValidationResult.worst(result, ValidationResult.WARNING);
        }

        List<String> unexpected = List.of();

        if (rule.isFlagUnexpected() && !requirements.isEmpty()) {
            boolean allJudged = findings.stream().noneMatch(f -> f.status() == Status.INDETERMINATE);

            if (allJudged) {
                unexpected = series.stream()
                        .filter(s -> requirements.stream().noneMatch(r -> Wildcard.matches(r.getPattern(), s.value(r.getAttribute()))))
                        .map(SeriesData::label)
                        .toList();

                if (!unexpected.isEmpty()) {
                    result = ValidationResult.worst(result, ValidationResult.WARNING);
                }
            } else {
                notes.add("Unexpected series were not checked because some requirements could not be judged.");
            }
        }

        boolean headerUsed = findings.stream().anyMatch(f -> f.status() != Status.INDETERMINATE && f.attribute().isHeaderAttribute());
        ValidationEvidence evidence = headerUsed ? ValidationEvidence.HEADER_ATTRIBUTES : ValidationEvidence.DESCRIPTION_ONLY;

        return new Evaluation(result, evidence, findings, unexpected, notes, series.size());
    }

    private static RequirementFinding judge(ProtocolRequirementEntity r, List<SeriesData> series) {
        List<SeriesData> reporting = series.stream().filter(s -> s.value(r.getAttribute()) != null && !s.value(r.getAttribute()).isBlank()).toList();
        List<SeriesData> matches = reporting.stream().filter(s -> Wildcard.matches(r.getPattern(), s.value(r.getAttribute()))).toList();
        List<String> labels = matches.stream().map(SeriesData::label).toList();

        Status status;
        String note = null;

        if (reporting.isEmpty()) {
            status = Status.INDETERMINATE;
            note = "The archive does not report " + r.getAttribute().label().toLowerCase() + " for this study.";
        } else if (matches.size() < r.getMinCount()) {
            if (reporting.size() < series.size()) {
                status = Status.INDETERMINATE;
                note = "Only " + reporting.size() + " of " + series.size() + " series report "
                        + r.getAttribute().label().toLowerCase() + ", so the missing match may be among the others.";
            } else {
                status = Status.NOT_MET;
                note = "Found " + matches.size() + ", at least " + r.getMinCount() + " needed.";
            }
        } else if (r.getMaxCount() != null && matches.size() > r.getMaxCount()) {
            status = Status.NOT_MET;
            note = "Found " + matches.size() + ", at most " + r.getMaxCount() + " allowed.";
        } else {
            status = Status.MET;
        }

        return new RequirementFinding(r.getId(), r.getName(), r.getAttribute(), r.getPattern(), r.getMinCount(), r.getMaxCount(),
                r.getSeverity(), status, matches.size(), labels, note);
    }

    /**
     * A digest of what the archive reported. A staff override is tied to it: if the series change, the override no longer
     * applies and the study is judged again.
     */
    public static String fingerprint(List<SeriesData> series) {
        List<String> lines = series.stream()
                .sorted(Comparator.comparing(s -> s.seriesInstanceUid() == null ? "" : s.seriesInstanceUid()))
                .map(s -> String.join("|", nz(s.seriesInstanceUid()), nz(s.seriesNumber()), nz(s.modality()), nz(s.seriesDescription()),
                        nz(s.protocolName()), nz(s.sequenceName()), nz(s.manufacturer()), nz(s.instanceCount())))
                .toList();

        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(String.join("\n", lines).getBytes(StandardCharsets.UTF_8));

            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }

    private static String nz(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
