package zw.co.zimedis.core.national;

import static zw.co.zimedis.core.national.NationalAccess.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

interface InstitutionalDirectoryAdapter {
    String INSTITUTIONAL = "institutional-directory-v1";
    String FHIR_R4 = "fhir-r4-location-v1";
    Set<String> CONTRACTS = Set.of(INSTITUTIONAL,FHIR_R4);

    List<Entry> decode(JsonNode payload);

    static InstitutionalDirectoryAdapter forVersion(String version) {
        return switch(version) {
            case INSTITUTIONAL -> InstitutionalDirectoryAdapter::institutional;
            case FHIR_R4 -> InstitutionalDirectoryAdapter::fhir;
            default -> throw bad("Unsupported directory contract");
        };
    }

    private static List<Entry> institutional(JsonNode body) {
        JsonNode rows = body.path("facilities");
        checkRows(rows);
        var records = new ArrayList<Entry>();
        for (JsonNode row : rows) {
            records.add(entry(row,"externalId",row.path("province"),row.path("locality")));
        }
        return unique(records);
    }

    private static List<Entry> fhir(JsonNode body) {
        if (!"Bundle".equals(body.path("resourceType").asText()) || !"collection".equals(body.path("type").asText())) {
            throw bad("Provide a FHIR R4 collection Bundle");
        }
        JsonNode rows = body.path("entry");
        checkRows(rows);
        var records = new ArrayList<Entry>();
        for (JsonNode row : rows) {
            JsonNode resource = row.path("resource");
            if (!"Location".equals(resource.path("resourceType").asText()) || !"active".equals(resource.path("status").asText())
                || !"instance".equals(resource.path("mode").asText("instance"))
                || !text(resource.path("id")).matches("[A-Za-z0-9.-]{1,64}")) {
                throw bad("Only active physical FHIR R4 Location resources are accepted");
            }
            JsonNode address = resource.path("address");
            if (!"ZW".equals(address.path("country").asText()) && !"Zimbabwe".equalsIgnoreCase(address.path("country").asText())) {
                throw bad("The location must be in Zimbabwe");
            }
            records.add(entry(resource,"id",address.path("state"),address.path("city")));
        }
        return unique(records);
    }

    private static Entry entry(JsonNode object,String id,JsonNode province,JsonNode locality) {
        return new Entry(reference(text(object.path(id))),label(text(object.path("name")),160),
            label(text(province),120),label(text(locality),120));
    }

    private static String text(JsonNode value) {
        return value.isTextual() ? value.textValue() : "";
    }

    private static void checkRows(JsonNode rows) {
        if (!rows.isArray() || rows.isEmpty() || rows.size()>100) throw bad("Provide between one and 100 directory locations");
    }

    private static List<Entry> unique(List<Entry> records) {
        var ids = new HashSet<String>();
        if (records.stream().anyMatch(record -> !ids.add(record.externalId()))) throw bad("Duplicate external location reference");
        return records;
    }

    record Entry(String externalId,String name,String province,String locality) {}
}
