package gov.nasa.ammos.plandev.merlin.server.models;

import gov.nasa.ammos.plandev.constraints.model.EvaluationEnvironment;
import gov.nasa.ammos.plandev.merlin.protocol.types.Duration;
import gov.nasa.ammos.plandev.procedural.timeline.Interval;
import gov.nasa.ammos.plandev.procedural.timeline.payloads.ExternalEvent;
import gov.nasa.ammos.plandev.procedural.timeline.payloads.ExternalSource;
import gov.nasa.ammos.plandev.types.Plan;
import gov.nasa.ammos.plandev.types.Timestamp;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

public final class ReadonlyPlanTest {

  @Test
  public void shouldReturnEachExternalEventOnceOnEveryCall() {
    // GIVEN a plan linked to two derivation groups, with one event in each
    final var eventsByDerivationGroup = new HashMap<String, List<ExternalEvent>>();
    eventsByDerivationGroup.put("GroupA", new ArrayList<>(List.of(event("GroupA"))));
    eventsByDerivationGroup.put("GroupB", new ArrayList<>(List.of(event("GroupB"))));

    final var plan = new ReadonlyPlan(
        new Plan(
            "plan",
            new Timestamp(Instant.parse("2023-01-01T00:00:00Z")),
            new Timestamp(Instant.parse("2023-01-02T00:00:00Z")),
            Map.of(),
            Map.of()),
        new EvaluationEnvironment(Map.of(), Map.of(), eventsByDerivationGroup));

    // WHEN the events are queried twice, as two constraints of one check do
    final var firstCall = plan.events().collect();
    final var secondCall = plan.events().collect();

    // THEN each call returns the two events
    assertEquals(2, firstCall.size());
    assertEquals(2, secondCall.size());
  }

  private static ExternalEvent event(final String derivationGroup) {
    return new ExternalEvent(
        "Event_01",
        "TestType",
        new ExternalSource(derivationGroup + ".json", derivationGroup, Map.of()),
        Map.of(),
        Interval.between(Duration.ZERO, Duration.HOUR));
  }
}
