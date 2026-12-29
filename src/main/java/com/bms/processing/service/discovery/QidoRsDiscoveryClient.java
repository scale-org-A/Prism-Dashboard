package com.bms.processing.service.discovery;

import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.service.discovery.DiscoveryException.Kind;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lists studies and the series of a study through DICOMweb QIDO-RS ({@code GET {base}/studies}, {@code .../series}).
 * Read-only. The HTTP behaviour that matters for an archive in production (no redirects, bounded responses, fixed error
 * messages, credentials by environment variable) lives in {@link QidoTransport}.
 *
 * Study listings are paged ({@code limit}/{@code offset}): a request per page, stopping when a page is short, when the
 * cap is reached, or when the server ignores paging and repeats itself.
 */
@Component
public class QidoRsDiscoveryClient implements StudyDiscoveryClient, SeriesMetadataClient {

    /** Most series asked for in one request. A study with more is refused rather than judged on a partial list. */
    static final int MAX_SERIES = 1000;

    private static final DateTimeFormatter DA = DateTimeFormatter.BASIC_ISO_DATE;

    private final QidoTransport transport;
    private final ObjectMapper mapper = new ObjectMapper();

    public QidoRsDiscoveryClient(Environment environment) {
        this.transport = new QidoTransport(environment);
    }

    @Override
    public String methodName() {
        return "QIDO";
    }

    @Override
    public StudyListing listStudies(DicomDiscoveryEndpointEntity endpoint, LocalDate studyDate, int maxResults)
            throws DiscoveryException {
        transport.baseUrl(endpoint); // fails early when no URL is configured

        String authorization = transport.authorizationHeader(endpoint);
        HttpClient client = transport.client(endpoint);

        int pageSize = Math.max(1, Math.min(endpoint.getPageSize(), maxResults));
        List<DiscoveredStudyData> studies = new ArrayList<>();
        String firstUidOfPreviousPage = null;
        int offset = 0;

        while (studies.size() < maxResults) {
            List<DiscoveredStudyData> page = fetchPage(client, endpoint, authorization, studyDate, offset, pageSize);

            if (page.isEmpty()) {
                return new StudyListing(studies, false);
            }

            String firstUid = page.get(0).studyInstanceUid();

            if (firstUid != null && firstUid.equals(firstUidOfPreviousPage)) {
                // The server ignores offset and keeps returning the same page: stop rather than loop.
                return new StudyListing(studies, false);
            }

            firstUidOfPreviousPage = firstUid;

            for (DiscoveredStudyData study : page) {
                if (studies.size() >= maxResults) {
                    return new StudyListing(studies, true);
                }

                studies.add(study);
            }

            if (page.size() < pageSize) {
                return new StudyListing(studies, false);
            }

            offset += page.size();
        }

        return new StudyListing(studies, true);
    }

    /**
     * 10202026 One study by its Study Instance UID ({@code GET {base}/studies?StudyInstanceUID=...}): the lookup the study-arrival relay
     * makes once a reported study has settled. Never lists or pages anything. Empty when the archive does not (yet) know the UID.
     */
    public java.util.Optional<DiscoveredStudyData> findStudy(DicomDiscoveryEndpointEntity endpoint, String studyInstanceUid) throws DiscoveryException {
        SeriesMetadataClient.requireUid(studyInstanceUid);

        String base = transport.baseUrl(endpoint);
        String authorization = transport.authorizationHeader(endpoint);

        StringBuilder query = new StringBuilder("StudyInstanceUID=").append(URLEncoder.encode(studyInstanceUid, StandardCharsets.UTF_8)).append("&limit=2");

        for (String include : List.of("00080061", "00201206", "00201208", "00100021", "00081030", "00100030", "00100040")) {
            query.append("&includefield=").append(include);
        }

        byte[] body = transport.get(transport.client(endpoint), endpoint, authorization, URI.create(base + "/studies?" + query), "study");

        if (body.length == 0) {
            return java.util.Optional.empty();
        }

        return parse(body).stream().filter(s -> studyInstanceUid.equals(s.studyInstanceUid())).findFirst();
    }

    @Override
    public List<SeriesData> listSeries(DicomDiscoveryEndpointEntity endpoint, String studyInstanceUid) throws DiscoveryException {
        SeriesMetadataClient.requireUid(studyInstanceUid);

        String base = transport.baseUrl(endpoint);
        String authorization = transport.authorizationHeader(endpoint);

        StringBuilder query = new StringBuilder("limit=").append(MAX_SERIES);

        // attributes that are optional in the standard: ask for them explicitly
        for (String include : List.of("0008103E", "00181030", "00180024", "00080070", "00200011", "00080060", "00201209")) {
            query.append("&includefield=").append(include);
        }

        URI uri = URI.create(base + "/studies/" + URLEncoder.encode(studyInstanceUid, StandardCharsets.UTF_8) + "/series?" + query);
        byte[] body = transport.get(transport.client(endpoint), endpoint, authorization, uri, "series");

        if (body.length == 0) {
            return List.of();
        }

        List<SeriesData> series = parseSeries(body);

        if (series.size() >= MAX_SERIES) {
            throw new DiscoveryException(Kind.PROTOCOL, "The study has more series than can be validated.");
        }

        return series;
    }

    // ------------------------------------------------------------------ one request

    private List<DiscoveredStudyData> fetchPage(
            HttpClient client,
            DicomDiscoveryEndpointEntity endpoint,
            String authorization,
            LocalDate studyDate,
            int offset,
            int limit
    ) throws DiscoveryException {
        byte[] body = transport.get(client, endpoint, authorization, buildUri(endpoint, studyDate, offset, limit), "study");

        return body.length == 0 ? List.of() : parse(body);
    }

    private URI buildUri(DicomDiscoveryEndpointEntity endpoint, LocalDate studyDate, int offset, int limit) throws DiscoveryException {
        StringBuilder query = new StringBuilder();
        query.append("StudyDate=").append(DA.format(studyDate));
        query.append("&limit=").append(limit);
        query.append("&offset=").append(offset);

        if (endpoint.getModalityFilter() != null && !endpoint.getModalityFilter().isBlank()) {
            query.append("&ModalitiesInStudy=").append(URLEncoder.encode(endpoint.getModalityFilter().trim(), StandardCharsets.UTF_8));
        }

        // Ask explicitly for the attributes that are optional in the standard: counts, issuer, description.
        for (String include : List.of("00080061", "00201206", "00201208", "00100021", "00081030", "00100030", "00100040")) {
            query.append("&includefield=").append(include);
        }

        return URI.create(transport.baseUrl(endpoint) + "/studies?" + query);
    }

    // ------------------------------------------------------------------ DICOM JSON

    List<DiscoveredStudyData> parse(byte[] json) throws DiscoveryException {
        JsonNode root = readArray(json, "studies");
        List<DiscoveredStudyData> studies = new ArrayList<>();

        for (JsonNode item : root) {
            String uid = text(item, "0020000D");

            if (uid == null) {
                continue; // an entry without a Study Instance UID cannot be tracked
            }

            studies.add(new DiscoveredStudyData(
                    uid,
                    text(item, "00100020"),
                    text(item, "00100021"),
                    personName(item, "00100010"),
                    date(text(item, "00100030")),
                    text(item, "00100040"),
                    text(item, "00080050"),
                    date(text(item, "00080020")),
                    text(item, "00080030"),
                    text(item, "00081030"),
                    modalities(item.path("00080061")),
                    integer(item, "00201206"),
                    integer(item, "00201208")
            ));
        }

        return studies;
    }

    List<SeriesData> parseSeries(byte[] json) throws DiscoveryException {
        JsonNode root = readArray(json, "series");
        Map<String, SeriesData> byUid = new LinkedHashMap<>();

        for (JsonNode item : root) {
            String uid = text(item, "0020000E");

            if (uid == null) {
                continue; // a series without a Series Instance UID cannot be told apart from another
            }

            byUid.putIfAbsent(uid, new SeriesData(
                    uid,
                    integer(item, "00200011"),
                    text(item, "00080060"),
                    text(item, "0008103E"),
                    text(item, "00181030"),
                    text(item, "00180024"),
                    text(item, "00080070"),
                    integer(item, "00201209")
            ));
        }

        return new ArrayList<>(byUid.values());
    }

    private JsonNode readArray(byte[] json, String what) throws DiscoveryException {
        JsonNode root;

        try {
            root = mapper.readTree(json);
        } catch (IOException ex) {
            throw new DiscoveryException(Kind.PROTOCOL, "The DICOMweb response is not valid JSON.", ex);
        }

        if (root == null || !root.isArray()) {
            throw new DiscoveryException(Kind.PROTOCOL, "The DICOMweb response is not a list of " + what + ".");
        }

        return root;
    }

    private static String text(JsonNode item, String tag) {
        JsonNode value = item.path(tag).path("Value");

        if (!value.isArray() || value.isEmpty() || value.get(0).isNull()) {
            return null;
        }

        JsonNode first = value.get(0);
        String text = first.isTextual() ? first.asText() : first.toString();

        return text.isBlank() ? null : text.trim();
    }

    private static String personName(JsonNode item, String tag) {
        JsonNode value = item.path(tag).path("Value");

        if (!value.isArray() || value.isEmpty()) {
            return null;
        }

        JsonNode first = value.get(0);
        String name = first.isObject() ? first.path("Alphabetic").asText(null) : first.asText(null);

        return name == null || name.isBlank() ? null : name.trim();
    }

    private static Integer integer(JsonNode item, String tag) {
        JsonNode value = item.path(tag).path("Value");

        if (!value.isArray() || value.isEmpty() || value.get(0).isNull()) {
            return null;
        }

        JsonNode first = value.get(0);

        try {
            return first.isNumber() ? first.asInt() : Integer.valueOf(first.asText().trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String modalities(JsonNode node) {
        JsonNode value = node.path("Value");

        if (!value.isArray() || value.isEmpty()) {
            return null;
        }

        List<String> codes = new ArrayList<>();
        value.forEach(v -> codes.add(v.asText()));

        return String.join(",", codes);
    }

    static LocalDate date(String value) {
        if (value == null || value.length() < 8) {
            return null;
        }

        try {
            return LocalDate.parse(value.substring(0, 8), DA);
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
