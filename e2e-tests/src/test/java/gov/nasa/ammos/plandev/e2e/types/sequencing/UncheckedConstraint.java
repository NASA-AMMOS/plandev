package gov.nasa.ammos.plandev.e2e.types.sequencing;

import gov.nasa.ammos.plandev.e2e.types.ConstraintInvocationId;
import javax.json.JsonObject;
import javax.json.JsonValue;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A record of an unchecked constraint from Sequencing's sequence expansion endpoint.
 * Unlike constraints on a specification, "revision" is a concrete value and the "order" and "enabled" fields are omitted.
 */
public record UncheckedConstraint (
    ConstraintInvocationId invocationId,
    int revision,
    JsonObject arguments
) {

  public UncheckedConstraint(ConstraintInvocationId invocationId, int revision) {
    this(invocationId, revision, JsonValue.EMPTY_JSON_OBJECT);
  }

  public static UncheckedConstraint fromJSON(JsonObject json) {
    return new UncheckedConstraint(
        new ConstraintInvocationId(
            json.getInt("constraint_id"),
            json.getInt("constraint_invocation_id")
        ),
        json.getInt("constraint_revision"),
        json.getJsonObject("arguments")
    );
  }

  @Override
  public boolean equals(Object o) {
    if (o instanceof UncheckedConstraint other){
      assertEquals(this.invocationId, other.invocationId);
      assertEquals(this.revision, other.revision);
      assertEquals(this.arguments, other.arguments);
      return true;
    } else {
      return false;
    }
  }
}
