package gov.nasa.ammos.plandev.e2e.types.sequencing;

import javax.json.JsonObject;
import javax.json.JsonValue;
import java.util.List;

public record TemplateExpansionRequest(
    int id,
    List<String> seqIds,
    int simDatasetId,
    String requestReason,
    boolean force,
    String requestedBy,
    Integer constraintRequestId,
    boolean success,
    JsonObject reason,
    List<JsonObject> suppressedWarnings,
    List<ExpandedTemplate> results
) {
  public static TemplateExpansionRequest fromJSON(JsonObject json) {
    final var results = json.getJsonArray("results").getValuesAs(ExpandedTemplate::fromJSON);
    final var seqIds = json.getJsonArray("seq_ids").getValuesAs(JsonValue::toString);

    return new TemplateExpansionRequest(
        json.getInt("id"),
        seqIds,
        json.getInt("simulation_dataset_id"),
        json.isNull("request_reason") ? null : json.getString("request_reason"),
        json.getBoolean("force"),
        json.getString("requested_by"),
        json.isNull("constraint_request_id") ? null : json.getInt("constraint_request_id"),
        json.getBoolean("success"),
        json.isNull("reason") ? null : json.getJsonObject("reason"),
        json.isNull("suppressed_warnings")
            ? null
            : json.getJsonArray("suppressed_warnings").getValuesAs(JsonValue::asJsonObject),
        results
    );
  }
}
