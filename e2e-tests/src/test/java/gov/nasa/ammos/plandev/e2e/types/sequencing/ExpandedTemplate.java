package gov.nasa.ammos.plandev.e2e.types.sequencing;

import javax.json.JsonObject;

public record ExpandedTemplate(
    String seqId,
    int simDatasetId,
    String expandedTemplate
) {
  public static ExpandedTemplate fromJSON(JsonObject json) {
    return new ExpandedTemplate(
        json.getString("seq_id"),
        json.getInt("simulation_dataset_id"),
        json.getString("expanded_template")
    );
  }
}
