package gov.nasa.ammos.plandev.e2e.sequencing;

import com.microsoft.playwright.Playwright;
import gov.nasa.ammos.plandev.e2e.types.ConstraintInvocationId;
import gov.nasa.ammos.plandev.e2e.types.sequencing.ExpandedTemplate;
import gov.nasa.ammos.plandev.e2e.types.SimulationDataset.SimulationStatus;
import gov.nasa.ammos.plandev.e2e.types.SimulationResponse;
import gov.nasa.ammos.plandev.e2e.types.sequencing.UncheckedConstraint;
import gov.nasa.ammos.plandev.e2e.utils.GatewayRequests;
import gov.nasa.ammos.plandev.e2e.utils.HasuraRequests;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import javax.json.Json;
import javax.json.JsonObject;
import javax.json.JsonValue;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("sequencing")
@Tag("constraints")
public class CommandExpansionConstraintsTests {
  // Requests
  private static Playwright playwright;
  private static HasuraRequests hasura;

  // Constant test data shared across all tests
  private static int modelId;
  private static int commandDictId;
  private static int parcelId;
  private static int growTemplateId;
  private static int biteTemplateId;
  private static int sequenceFilterId;

  private static ConstraintInvocationId goodConstraintInvocationId;
  private final static String goodConstraintDefinition =
      """
      export default (): Constraint => Real.Resource('/fruit').lessThanOrEqual(4);
      """;
  private static int violationConstraintId;
  private final static String violationConstraintDefinition =
      """
      export default (): Constraint => Real.Resource('/fruit').lessThanOrEqual(0);
      """;
  private static int errorConstraintId;
  private final static String errorConstraintDefinition =
      """
      export default (): Constraint => { aaaaaaaa }
      """;

  // Per-test test data
  private int planId;
  private SimulationResponse initialSimulation;
  private ConstraintInvocationId violationConstraintInvocationId;
  private ConstraintInvocationId errorConstraintInvocationId;

  private String initialSimSeqId;

  @BeforeAll
  static void beforeAll() throws IOException {
    playwright = Playwright.create();
    hasura = new HasuraRequests(playwright);

    // Create shared test data
    try(final var gateway = new GatewayRequests(playwright)) {
      final var jarId = gateway.getBanananationJarId();
      modelId = hasura.createMissionModel(
          jarId,
          "Banananation (sequencing tests)",
          "plandev_sequencing_tests",
          "Constraints Command Expansion Tests");
    }

    // Constraints Data
    goodConstraintInvocationId = hasura.insertModelConstraint(
        "Fruit Threshold (Command Expansion Tests)",
        modelId,
        goodConstraintDefinition,
        "A valid constraint that will check that /fruit is at or below 3."
    );
    violationConstraintId = hasura.insertEDSLConstraint(
        "Violation Constraint (Command Expansion Tests)",
        "An invalid constraint that will raise violations during constraint validation",
        violationConstraintDefinition
    );
    errorConstraintId = hasura.insertEDSLConstraint(
        "Error Constraint (Command Expansion Tests)",
        "An invalid constraint that will error out during compilation.",
        errorConstraintDefinition
    );

    // Sequencing Data
    commandDictId = hasura.putCommandDictionary();
    parcelId = hasura.createParcel("Constraints Command Expansion Tests", commandDictId);

    growTemplateId = hasura.insertSequenceTemplate(parcelId, modelId, "GrowBanana");
    biteTemplateId = hasura.insertSequenceTemplate(parcelId, modelId, "BiteBanana");

    sequenceFilterId = hasura.insertSequenceFilter(modelId, "GrowBanana", "BiteBanana");
  }

  @AfterAll
  static void afterAll() throws IOException {
    // Cleanup shared test data
    hasura.deleteSequenceTemplate(growTemplateId);
    hasura.deleteSequenceTemplate(biteTemplateId);

    hasura.deleteParcel(parcelId);
    hasura.deleteCommandDictionary(commandDictId);

    hasura.deleteConstraint(goodConstraintInvocationId.id());
    hasura.deleteConstraint(violationConstraintId);
    hasura.deleteConstraint(errorConstraintId);
    hasura.deleteMissionModel(modelId);

    // Cleanup RQs
    hasura.close();
    playwright.close();
  }

  @BeforeEach
  void beforeEach() throws IOException {
    planId = hasura.createPlan(modelId, "Command Expansion Test Plan","24:00:00", "2020-001T00:00:00Z");

    // Place two activities such that they won't violate the main constraint
    hasura.insertActivityDirective(planId, "BiteBanana", "01:00:00", JsonValue.EMPTY_JSON_OBJECT);
    hasura.insertActivityDirective(planId, "GrowBanana", "02:00:00", JsonValue.EMPTY_JSON_OBJECT);

    // Add constraints that will raise violations and error
    violationConstraintInvocationId = hasura.insertPlanConstraint(planId, violationConstraintId);
    errorConstraintInvocationId = hasura.insertPlanConstraint(planId, errorConstraintId);

    // Disable them by default
    hasura.updatePlanConstraintSpecEnabled(violationConstraintInvocationId, false);
    hasura.updatePlanConstraintSpecEnabled(errorConstraintInvocationId, false);

    // Command Expansion requires at minimum one simulation
    initialSimulation = hasura.awaitSimulation(planId);
    final var simDataset = hasura.getSimulationDataset(initialSimulation.simDatasetId());

    // Set up a sequence to work with this default simulation
    initialSimSeqId = UUID.randomUUID().toString();
    hasura.insertSequence(initialSimSeqId, initialSimulation.simDatasetId());
    hasura.applySequenceFilter(simDataset, sequenceFilterId, initialSimSeqId);
  }

  @AfterEach
  public void afterEach() throws IOException {
    hasura.deleteSequence(initialSimSeqId, initialSimulation.simDatasetId());
    hasura.deletePlan(planId);
  }

  //region Helpers
  /**
   * Generate the expected output of sequence expansion.
   */
  private String expectedExpansionResults(String seqId, int simDatasetId, int planId) {
    return """
      @ID "%s"
      @METADATA "simulationDatasetId" %d
      @METADATA "planId" %d
      @METADATA "timeSorted" false

      C ECHO "BiteBanana"
      C ECHO "GrowBanana"
      """.formatted(seqId, simDatasetId, planId);
  }

  /**
   * Expand a sequence and assert it was successful.
   * @return Any warnings that were suppressed during the expansion run.
   */
  private List<JsonObject> expectSuccessfulExpansion(String seqId, SimulationResponse simDataset, Boolean force) {
    // Expansion does not throw
    final var expansionRequest = assertDoesNotThrow(() -> hasura.expandSequenceTemplates(simDataset.simDatasetId(), force, seqId));

    // There should be one expanded templates in the db now, as one sequence was expanded
    assertEquals(1, expansionRequest.results().size());

    final var expectedExpandedTemplate = new ExpandedTemplate(seqId, simDataset.simDatasetId(), expectedExpansionResults(seqId, simDataset.simDatasetId(), planId));
    final var actualExpandedTemplate = expansionRequest.results().getFirst();

    assertEquals(expectedExpandedTemplate, actualExpandedTemplate);

    // Return any suppressed warnings from the request
    return expansionRequest.suppressedWarnings();
  }

  /**
   * Check constraints and expect no violations and no errors.
   */
  private void expectSuccessfulConstraints(int planId, SimulationResponse simDataset) throws IOException {
    final var results = hasura.checkConstraintsJustResults(planId, simDataset.simDatasetId());
    // Assert that the results are successful (no violations and no errors)
    for(final var res : results) {
      assertTrue(res.success());
      assertTrue(res.errors().isEmpty());
      assertTrue(res.result().isPresent());
      assertTrue(res.result().get().violations().isEmpty());
    }
  }
  //endregion

  //region Method Arguments
  /**
   * Returns a Stream of Arguments with three entries for each non-success SimulationStatus: null (no force flag), true, false
   */
  static Stream<Arguments> badSimStates() {
    final Stream.Builder<Arguments> argStreamBuilder = Stream.builder();
    Arrays.stream(SimulationStatus.values())
          .filter(status -> status != SimulationStatus.success)
          .forEach(status -> {
            argStreamBuilder.accept(Arguments.arguments(status, null));
            argStreamBuilder.accept(Arguments.arguments(status, true));
            argStreamBuilder.accept(Arguments.arguments(status, false));
          });

    return argStreamBuilder.build();
  }

  /**
   * Returns a Stream of Arguments with three entries for each SimulationStatus: null (no force flag), true, false
   */
  static Stream<Arguments> canceledSimStates() {
    final Stream.Builder<Arguments> argStreamBuilder = Stream.builder();
    Arrays.stream(SimulationStatus.values())
          .forEach(status -> {
            argStreamBuilder.accept(Arguments.arguments(status, null));
            argStreamBuilder.accept(Arguments.arguments(status, true));
            argStreamBuilder.accept(Arguments.arguments(status, false));
          });

    return argStreamBuilder.build();
  }
  //endregion

  /**
   * Regardless of the status of the force flag, a simulation in a non-successful state is not valid for command expansion.
   */
  @ParameterizedTest(name = "simulation status is {0}, force flag is {1}")
  @MethodSource("badSimStates")
  void nonSuccessfulSimFails(SimulationStatus status, Boolean force) throws IOException {
    hasura.setSimStatus(initialSimulation.simDatasetId(), status);
    final var ex = hasura.expandFailingSequenceTemplates(
        initialSimulation.simDatasetId(),
        force,
        initialSimSeqId);

    // Check general properties
    final var formattedError = ex.getActionError();
    assertEquals("INVALID_SIMULATION_DATASET", formattedError.getString("type"));
    assertEquals("sequencing_server", formattedError.getString("service"));

    // Check message -- failed has a unique message
    assertEquals(
        "Cannot use simulation dataset %d: Simulation %s."
            .formatted(
                initialSimulation.simDatasetId(),
                status == SimulationStatus.failed ? "failed" : "is not complete"),
        formattedError.getString("message"));

    // Check attached data object
    assertTrue(formattedError.containsKey("data"));
    final var feData = formattedError.getJsonObject("data");
    assertEquals(2, feData.size());
    assertEquals(initialSimulation.simDatasetId(), feData.getInt("simulationDatasetId"));
    assertEquals(status, SimulationStatus.valueOf(feData.getString("simulationStatus")));
  }

  /**
   * Regardless of the status of the force flag, a canceled simulation is not valid for command expansion.
   */
  @ParameterizedTest(name = "simulation status is {0}, force flag is {1}")
  @MethodSource("canceledSimStates")
  void canceledSimFails(SimulationStatus status, Boolean force) throws IOException {
    // Set status and cancel flag
    hasura.setSimStatus(initialSimulation.simDatasetId(), status);
    hasura.markSimCanceled(initialSimulation.simDatasetId());

    final var ex = hasura.expandFailingSequenceTemplates(
        initialSimulation.simDatasetId(),
        force,
        initialSimSeqId);

    // Check general properties
    final var formattedError = ex.getActionError();
    assertEquals("INVALID_SIMULATION_DATASET", formattedError.getString("type"));
    assertEquals("sequencing_server", formattedError.getString("service"));
    assertEquals(
        "Cannot use simulation dataset %d: Simulation was canceled.".formatted(initialSimulation.simDatasetId()),
        formattedError.getString("message"));

    // Check attached data object
    assertTrue(formattedError.containsKey("data"));
    final var feData = formattedError.getJsonObject("data");
    assertEquals(1, feData.size());
    assertEquals(initialSimulation.simDatasetId(), feData.getInt("simulationDatasetId"));
  }

  /**
   * Regardless of the status of the force flag, a nonexistent simulation is not valid for command expansion.
   */
  @ParameterizedTest(name = "force flag is {0}")
  @NullSource
  @ValueSource(booleans = {true, false})
  void nonexistentSimFails(Boolean force) {
    final var ex = hasura.expandFailingSequenceTemplates(
        -1,
        force,
        initialSimSeqId);

    // Check general properties
    final var formattedError = ex.getActionError();
    assertEquals("NO_SUCH_SIMULATION_DATASET", formattedError.getString("type"));
    assertEquals("sequencing_server", formattedError.getString("service"));
    assertEquals(
        "No such simulation dataset exists with id -1.",
        formattedError.getString("message"));

    // Check attached data object
    assertTrue(formattedError.containsKey("data"));
    final var feData = formattedError.getJsonObject("data");
    assertEquals(1, feData.size());
    assertEquals(-1, feData.getInt("simulationDatasetId"));
  }

  /**
   * When running expansion with the force flag set to "false" (or unset),
   * if there are violations on the sim dataset's latest constraint run,
   * then expansion will fail.
   */
  @DisplayName("constraint violations block expansion")
  @ParameterizedTest(name = "force flag is {0}")
  @NullSource
  @ValueSource(booleans = {false})
  void constraintViolationsForceOff(Boolean force) throws IOException {
    // Enable the violation constraint
    hasura.updatePlanConstraintSpecEnabled(violationConstraintInvocationId, true);

    // Check constraints and confirm they have violations
    final var constraintResults = hasura.checkConstraintsJustResults(planId);
    assertTrue(constraintResults.stream().anyMatch(
        r -> r.result().isPresent() && !r.result().get().violations().isEmpty()));

    // Expansion should fail
    final var ex = hasura.expandFailingSequenceTemplates(
        initialSimulation.simDatasetId(),
        force,
        initialSimSeqId);

    // Check general properties
    final var formattedError = ex.getActionError();
    assertEquals("INVALID_CONSTRAINTS_RUN", formattedError.getString("type"));
    assertEquals("sequencing_server", formattedError.getString("service"));
    assertEquals("Unable to run template expansion: Preconditions failed. (To bypass precondition warnings, use the 'force' flag.)", formattedError.getString("message"));
    // Check attached data object
    assertTrue(formattedError.containsKey("data"));
    final var warnings = formattedError.getJsonObject("data").getJsonArray("warnings").getValuesAs(JsonValue::asJsonObject);
    assertEquals(1, warnings.size());
    final var warning = warnings.getFirst();
    assertEquals("There is 1 violation in the latest constraint run for simulation dataset %d."
                     .formatted(initialSimulation.simDatasetId()),
                 warning.getString("message"));
    // The warning has no data attached
    assertFalse(warning.containsKey("data"));
  }

  /**
   * When running expansion with the force flag set to "true",
   * if there are violations on the sim dataset's latest constraint run,
   * then expansion will ignore the violation and succeed.
   */
  @DisplayName("constraint violations don't block expansion when force = true")
  @Test
  void constraintViolationsForceOn() throws IOException {
    // Enable the violation constraint
    hasura.updatePlanConstraintSpecEnabled(violationConstraintInvocationId, true);

    // Check constraints and confirm they have violations
    final var constraintResults = hasura.checkConstraintsJustResults(planId);
    assertTrue(constraintResults.stream().anyMatch(
        r -> r.result().isPresent() && !r.result().get().violations().isEmpty()));

    // Expansion should still succeed
    final var results = expectSuccessfulExpansion(initialSimSeqId, initialSimulation, true);
    assertEquals(1, results.size());
    final var warning = results.getFirst();
    assertEquals("INVALID_CONSTRAINTS_RUN", warning.getString("type"));
    assertEquals("There is 1 violation in the latest constraint run for simulation dataset %d."
                     .formatted(initialSimulation.simDatasetId()),
                 warning.getString("message"));
    assertFalse(warning.containsKey("data"));
  }

  /**
   * When running expansion with the force flag set to "false" (or unset),
   * if there are errors on the sim dataset's latest constraint run,
   * then expansion will fail.
   */
  @DisplayName("constraint errors block expansion")
  @ParameterizedTest(name = "force flag is {0}")
  @NullSource
  @ValueSource(booleans = {false})
  void constraintErrorsForceOff(Boolean force) throws IOException {
    // Reenable the bad constraint
    hasura.updatePlanConstraintSpecEnabled(errorConstraintInvocationId, true);

    // Check constraints and confirm they have errors
    final var constraintResults = hasura.checkConstraintsJustResults(planId);
    assertTrue(constraintResults.stream().anyMatch(r -> !r.errors().isEmpty()));

    // Expansion should fail
    final var ex = hasura.expandFailingSequenceTemplates(
        initialSimulation.simDatasetId(),
        force,
        initialSimSeqId);

    // Check general properties
    final var formattedError = ex.getActionError();
    assertEquals("INVALID_CONSTRAINTS_RUN", formattedError.getString("type"));
    assertEquals("sequencing_server", formattedError.getString("service"));
    assertEquals("Unable to run template expansion: Preconditions failed. (To bypass precondition warnings, use the 'force' flag.)", formattedError.getString("message"));
    // Check the attached data object
    assertTrue(formattedError.containsKey("data"));
    final var warnings = formattedError.getJsonObject("data").getJsonArray("warnings").getValuesAs(JsonValue::asJsonObject);
    assertEquals(1, warnings.size());
    final var warning = warnings.getFirst();
    assertEquals("1 constraint encountered errors in latest constraint run for simulation dataset %d."
                     .formatted(initialSimulation.simDatasetId()),
                 warning.getString("message"));
    // The warning has no data attached
    assertFalse(warning.containsKey("data"));
  }

  /**
   * When running expansion with the force flag set to "true",
   * if there are errors on the sim dataset's latest constraint run,
   * then expansion will ignore the error and succeed.
   */
  @DisplayName("constraint errors don't block expansion when force = true")
  @Test
  void constraintErrorsForceOn() throws IOException {
    // Reenable the bad constraint
    hasura.updatePlanConstraintSpecEnabled(errorConstraintInvocationId, true);

    // Check constraints and confirm they have errors
    final var constraintResults = hasura.checkConstraintsJustResults(planId);
    assertTrue(constraintResults.stream().anyMatch(r -> !r.errors().isEmpty()));

    // Run expansion
    final var results = expectSuccessfulExpansion(initialSimSeqId, initialSimulation, true);
    assertEquals(1, results.size());
    final var warning = results.getFirst();
    assertEquals("INVALID_CONSTRAINTS_RUN", warning.getString("type"));
    assertEquals("1 constraint encountered errors in latest constraint run for simulation dataset %d."
                     .formatted(initialSimulation.simDatasetId()),
                 warning.getString("message"));
    assertFalse(warning.containsKey("data"));
  }

  /**
   * When running expansion with the force flag set to "false" (or unset),
   * if constraints have never been checked against the sim dataset,
   * then expansion will fail.
   */
  @DisplayName("no constraints checked block expansion")
  @ParameterizedTest(name = "force flag is {0}")
  @NullSource
  @ValueSource(booleans = {false})
  void noConstraintsForceOff(Boolean force) {
    // Run expansion without running constraints first
    final var ex = hasura.expandFailingSequenceTemplates(
        initialSimulation.simDatasetId(),
        force,
        initialSimSeqId);

    // Check general properties
    final var formattedError = ex.getActionError();
    assertEquals("INVALID_CONSTRAINTS_RUN", formattedError.getString("type"));
    assertEquals("sequencing_server", formattedError.getString("service"));
    assertEquals("Unable to run template expansion: Preconditions failed. (To bypass precondition warnings, use the 'force' flag.)", formattedError.getString("message"));
    // Check attached data object
    assertTrue(formattedError.containsKey("data"));
    final var warnings = formattedError.getJsonObject("data").getJsonArray("warnings").getValuesAs(JsonValue::asJsonObject);
    assertEquals(1, warnings.size());
    final var warning = warnings.getFirst();
    assertEquals("Constraints have not yet been checked against simulation dataset %d."
                     .formatted(initialSimulation.simDatasetId()),
                 warning.getString("message"));
    // The warning has no data attached
    assertFalse(warning.containsKey("data"));
  }

  /**
   * When running expansion with the force flag set to "true",
   * if constraints have never been checked against the sim dataset,
   * then expansion will ignore the lack of constraints and succeed.
   */
  @DisplayName("no constraints checked doesn't block expansion when force = true")
  @Test
  void noConstraintsForceOn() {
    final var results = expectSuccessfulExpansion(initialSimSeqId, initialSimulation, true);
    assertEquals(1, results.size());
    final var warning = results.getFirst();
    assertEquals("INVALID_CONSTRAINTS_RUN", warning.getString("type"));
    assertEquals("Constraints have not yet been checked against simulation dataset %d."
                     .formatted(initialSimulation.simDatasetId()),
                 warning.getString("message"));
    assertFalse(warning.containsKey("data"));
  }

  /**
   * Regardless of the status of the force flag,
   * if constraints have been checked and have no errors or violations,
   * then expansion will succeed.
   */
  @ParameterizedTest(name = "force flag is {0}")
  @NullSource
  @ValueSource(booleans = {true, false})
  void validConstraintsSuccess(Boolean force) throws IOException {
    // Check constraints
    final var constraintResults = hasura.checkConstraintsJustResults(planId);
    // Assert that the results are successful (no violations and no errors)
    for(final var res : constraintResults) {
      assertTrue(res.success());
      assertTrue(res.errors().isEmpty());
      assertTrue(res.result().isPresent());
      assertTrue(res.result().get().violations().isEmpty());
    }

    // Expand the sequence
    final var results = expectSuccessfulExpansion(initialSimSeqId, initialSimulation, force);
    assertTrue(results.isEmpty());
  }

  /**
   * When running expansion against the latest simulation dataset with the force flag set to "false" (or unset),
   * if constraints have successfully been checked, but that constraint run does not contain the entire constraint spec,
   * then expansion will fail.
   *
   * If the force flag is set to "true", expansion will ignore the mismatch and succeed.
   *
   * This check is skipped when running expansion against a "historical" simulation dataset.
   *
   * These tests cover the various ways a constraint spec can be different.
   */
  @Nested
  class ConstraintSpecMismatch {
    private SimulationResponse currentSimulation;
    private String currentSeqId;
    private static int fruitThresholdConstraintId;
    private ConstraintInvocationId multiversionedConstraintInvocationId;

    @BeforeAll
    static void beforeAll() throws IOException {
      try(final var gateway = new GatewayRequests(playwright)) {
        final int jarId = gateway.uploadJarFile("build/libs/FruitThresholdConstraint.jar");
        fruitThresholdConstraintId = hasura.insertProceduralConstraint("Expansion Fruit JAR", "", jarId);
      }
    }

    @AfterAll
    static void afterAll() throws IOException {
      hasura.deleteConstraint(fruitThresholdConstraintId);
    }

    @BeforeEach
    void beforeEach() throws IOException {
      // Forcibly resimulate the plan, creating a "current simulation dataset"
      // distinct from the "historical" initial simulation dataset.
      currentSimulation = hasura.awaitSimulation(planId, true);
      final var simDataset = hasura.getSimulationDataset(currentSimulation.simDatasetId());

      // Set up a sequence to work with the new simulation
      currentSeqId = UUID.randomUUID().toString();
      hasura.insertSequence(currentSeqId, currentSimulation.simDatasetId());
      hasura.applySequenceFilter(simDataset, sequenceFilterId, currentSeqId);

      // Add a constraint that has multiple versions
      multiversionedConstraintInvocationId = hasura.insertPlanConstraint(
          "Multiversioned Constraint",
          planId,
          errorConstraintDefinition,
          "A valid constraint that will have multiple versions uploaded.");
      hasura.updateConstraintDefinition(multiversionedConstraintInvocationId.id(), goodConstraintDefinition);

      // Check constraints for both simulations
      expectSuccessfulConstraints(planId, initialSimulation);
      expectSuccessfulConstraints(planId, currentSimulation);
    }

    @AfterEach
    void afterEach() throws IOException {
      hasura.deleteConstraint(multiversionedConstraintInvocationId.id());
    }

    /**
     * All failures will have the same error regarding uncheck constraints.
     * These failures will also all only occur when using the "current" sim dataset
     *
     * @return the unchecked constraints inside the FormattedError, so that tests can examine it further as needed
     */
    private List<UncheckedConstraint> expectFailedExpansion(Boolean force) {
      final var ex = hasura.expandFailingSequenceTemplates(
          currentSimulation.simDatasetId(),
          force,
          currentSeqId);

      // Check general properties
      final var formattedError = ex.getActionError();
      assertEquals("INVALID_CONSTRAINTS_RUN", formattedError.getString("type"));
      assertEquals("sequencing_server", formattedError.getString("service"));
      assertEquals("Unable to run template expansion: Preconditions failed. (To bypass precondition warnings, use the 'force' flag.)", formattedError.getString("message"));

      // Check attached data object
      assertTrue(formattedError.containsKey("data"));
      final var feData = formattedError.getJsonObject("data");
      assertEquals(1, feData.size());

      // Get the list of warnings in the data object
      assertTrue(feData.containsKey("warnings"));
      final var warnings = feData.getJsonArray("warnings");

      // Assert that the only warning is the uncheckedCnstraints
      assertEquals(1, warnings.size());
      final var constraintWarning = warnings.getFirst().asJsonObject();
      assertEquals("INVALID_CONSTRAINTS_RUN", constraintWarning.getString("type"));
      assertTrue(constraintWarning.getString("message").endsWith("has not been checked."));

      // Return the list of the unchecked constraints so that tests can inspect them
      return constraintWarning
          .getJsonObject("data")
          .getJsonArray("uncheckedConstraints")
          .getValuesAs(UncheckedConstraint::fromJSON);
    }

    /**
     * All successes in this class will have an unchecked constraints warning.
     * These warnings will only occur when using the "current" sim dataset.
     *
     * @return the unchecked constraints in the warning, so tests can examine them further
     */
    private List<UncheckedConstraint> expectSuccessExpansion(boolean force) {
      final var results = expectSuccessfulExpansion(currentSeqId, currentSimulation, force);
      assertEquals(1, results.size());

      final var warning = results.getFirst();
      assertEquals("INVALID_CONSTRAINTS_RUN", warning.getString("type"));
      assertEquals("1 constraint has not been checked.", warning.getString("message"));
      assertTrue(warning.containsKey("data"));

      // Return the list of the unchecked constraints so that tests can inspect them
      return warning
          .getJsonObject("data")
          .getJsonArray("uncheckedConstraints")
          .getValuesAs(UncheckedConstraint::fromJSON);
    }

    /**
     * A previous disabled constraint was enabled after constraints were checked.
     *
     * When using the latest sim dataset, this will only pass when force is "true"
     */
    @ParameterizedTest(name = "force flag is {0}")
    @NullSource
    @ValueSource(booleans = {false, true})
    void constraintEnabledCurrentSim(Boolean force) throws IOException {
      // Enable the disabled constraint
      hasura.updatePlanConstraintSpecEnabled(errorConstraintInvocationId, true);

      final List<UncheckedConstraint> uncheckedConstraints;
      if (force != null && force) {
        uncheckedConstraints = expectSuccessExpansion(force);
      } else {
        uncheckedConstraints = expectFailedExpansion(force);
      }
      assertEquals(1, uncheckedConstraints.size());
      final var expected = new UncheckedConstraint(errorConstraintInvocationId, 0);
      assertEquals(expected, uncheckedConstraints.getFirst());
    }

    /**
     * A previous disabled constraint was enabled after constraints were checked.
     *
     * When using a historical sim, expansion will always pass in this case.
     */
    @ParameterizedTest(name = "force flag is {0}")
    @NullSource
    @ValueSource(booleans = {false, true})
    void constraintEnabledHistoricalSim(Boolean force) throws IOException {
      hasura.updatePlanConstraintSpecEnabled(errorConstraintInvocationId, true);
      final var results = expectSuccessfulExpansion(initialSimSeqId, initialSimulation, force);
      assertTrue(results.isEmpty());
    }

    /**
     * A new constraint was added after constraints were checked.
     *
     * When using the latest sim dataset, this will only pass when force is "true"
     */
    @ParameterizedTest(name = "force flag is {0}")
    @NullSource
    @ValueSource(booleans = {false, true})
    void constraintAddedCurrentSim(Boolean force) throws IOException {
      // Add a new invocation of a constraint
      final var newConstraintId = hasura.insertPlanConstraint(planId, goodConstraintInvocationId.id());

      final List<UncheckedConstraint> uncheckedConstraints;
      if (force != null && force) {
        uncheckedConstraints = expectSuccessExpansion(force);
      } else {
        uncheckedConstraints = expectFailedExpansion(force);
      }
      assertEquals(1, uncheckedConstraints.size());
      final var expected = new UncheckedConstraint(newConstraintId, 0);
      assertEquals(expected, uncheckedConstraints.getFirst());
    }

    /**
     * A new constraint was added after constraints were checked.
     *
     * When using a historical sim, expansion will always pass in this case.
     */
    @ParameterizedTest(name = "force flag is {0}")
    @NullSource
    @ValueSource(booleans = {false, true})
    void constraintAddedHistoricalSim(Boolean force) throws IOException {
      // Add a new invocation of a constraint
      hasura.insertPlanConstraint(planId, goodConstraintInvocationId.id());
      final var results = expectSuccessfulExpansion(initialSimSeqId, initialSimulation, force);
      assertTrue(results.isEmpty());
    }

    /**
     * A constraint had its version on the spec changed after constraints were checked.
     *
     * When using the latest sim dataset, this will only pass when force is "true"
     */
    @ParameterizedTest(name = "force flag is {0}")
    @NullSource
    @ValueSource(booleans = {false, true})
    void constraintVersionChangedCurrentSim(Boolean force) throws IOException {
      hasura.updatePlanConstraintSpecVersion(multiversionedConstraintInvocationId, 0);

      final List<UncheckedConstraint> uncheckedConstraints;
      if (force != null && force) {
        uncheckedConstraints = expectSuccessExpansion(force);
      } else {
        uncheckedConstraints = expectFailedExpansion(force);
      }
      assertEquals(1, uncheckedConstraints.size());
      final var expected = new UncheckedConstraint(multiversionedConstraintInvocationId, 0);
      assertEquals(expected, uncheckedConstraints.getFirst());
    }

    /**
     * A constraint had its version on the spec changed after constraints were checked.
     *
     * When using a historical sim, expansion will always pass in this case.
     */
    @ParameterizedTest(name = "force flag is {0}")
    @NullSource
    @ValueSource(booleans = {false, true})
    void constraintVersionChangedHistoricalSim(Boolean force) throws IOException {
      // Update the version from "latest" to 0
      hasura.updatePlanConstraintSpecVersion(multiversionedConstraintInvocationId, 0);

      final var results = expectSuccessfulExpansion(initialSimSeqId, initialSimulation, force);
      assertTrue(results.isEmpty());
    }

    /**
     * A constraint on the spec is using the "latest" version.
     * A new version of this constraint was uploaded after constraints were checked.
     *
     * When using the latest sim dataset, this will only pass when force is "true"
     */
    @ParameterizedTest(name = "force flag is {0}")
    @NullSource
    @ValueSource(booleans = {false, true})
    void constraintLatestVersionChangedCurrentSim(Boolean force) throws IOException {
      // Upload a new version of the multiversioned constraint
      hasura.updateConstraintDefinition(multiversionedConstraintInvocationId.id(), errorConstraintDefinition);

      final List<UncheckedConstraint> uncheckedConstraints;
      if (force != null && force) {
        uncheckedConstraints = expectSuccessExpansion(force);
      } else {
        uncheckedConstraints = expectFailedExpansion(force);
      }
      assertEquals(1, uncheckedConstraints.size());
      final var expected = new UncheckedConstraint(multiversionedConstraintInvocationId, 2);
      assertEquals(expected, uncheckedConstraints.getFirst());
    }

    /**
     * A constraint on the spec is using the "latest" version.
     * A new version of this constraint was uploaded after constraints were checked.
     *
     * When using a historical sim, expansion will always pass in this case.
     */
    @ParameterizedTest(name = "force flag is {0}")
    @NullSource
    @ValueSource(booleans = {false, true})
    void constraintLatestVersionChangedHistoricalSim(Boolean force) throws IOException {
      // Upload a new version of the multiversioned constraint
      hasura.updateConstraintDefinition(multiversionedConstraintInvocationId.id(), errorConstraintDefinition);

      final var results = expectSuccessfulExpansion(initialSimSeqId, initialSimulation, force);
      assertTrue(results.isEmpty());
    }

    /**
     * A constraint had its arguments changed after constraints were checked.
     *
     * When using the latest sim dataset, this will only pass when force is "true"
     */
    @ParameterizedTest(name = "force flag is {0}")
    @NullSource
    @ValueSource(booleans = {false, true})
    void constraintArgsChangedCurrentSim(Boolean force) throws IOException {
      // Add an invocation of a constraint with arguments to the plan.
      final var argConstraint = hasura.insertPlanConstraint(planId, fruitThresholdConstraintId);
      hasura.updateConstraintArguments(argConstraint, Json.createObjectBuilder()
                                                          .add("lowerBound", 1)
                                                          .add("upperBound", 5)
                                                          .build());
      // Check constraints again
      expectSuccessfulConstraints(planId, currentSimulation);

      // Change the arguments of the constraint
      final var newArgs = Json.createObjectBuilder()
                              .add("lowerBound", 0)
                              .add("upperBound", 1)
                              .build();
      hasura.updateConstraintArguments(argConstraint, newArgs);

      // Expansion should only pass when force is "true"
      final List<UncheckedConstraint> uncheckedConstraints;
      if (force != null && force) {
        uncheckedConstraints = expectSuccessExpansion(force);
      } else {
        uncheckedConstraints = expectFailedExpansion(force);
      }
      assertEquals(1, uncheckedConstraints.size());
      final var expected = new UncheckedConstraint(argConstraint, 0, newArgs);
      assertEquals(expected, uncheckedConstraints.getFirst());
    }

    /**
     * A constraint had its arguments changed after constraints were checked.
     *
     * When using a historical sim, expansion will always pass in this case.
     */
    @ParameterizedTest(name = "force flag is {0}")
    @NullSource
    @ValueSource(booleans = {false, true})
    void constraintArgsChangedHistoricalSim(Boolean force) throws IOException {
      // Add an invocation of a constraint with arguments to the plan.
      final var argConstraint = hasura.insertPlanConstraint(planId, fruitThresholdConstraintId);
      hasura.updateConstraintArguments(argConstraint, Json.createObjectBuilder()
                                                          .add("lowerBound", 1)
                                                          .add("upperBound", 5)
                                                          .build());
      // Check constraints again
      expectSuccessfulConstraints(planId, initialSimulation);

      // Change the arguments of the constraint
      hasura.updateConstraintArguments(argConstraint, Json.createObjectBuilder()
                                                          .add("lowerBound", 0)
                                                          .add("upperBound", 1)
                                                          .build());

      // Expansion should pass
      final var results = expectSuccessfulExpansion(initialSimSeqId, initialSimulation, force);
      assertTrue(results.isEmpty());
    }

    //region Not Constraint Mismatches
    /**
     * If a constraint had its revision set to "latest" has its version changed
     * to the specific revision that "latest" refers to (ie from "latest" to "1"),
     * then that change does NOT constitute a constraint spec mismatch.
     *
     * Expansion will always succeed in this case.
     */
    @DisplayName("spec matches when changed from latest to current version")
    @ParameterizedTest(name = "force flag is {0}")
    @NullSource
    @ValueSource(booleans = {false, true})
    void constraintLockedVersionEqualLatest(Boolean force) throws IOException {
      // Change the version from "latest" (concretely 1) to 1
      hasura.updatePlanConstraintSpecVersion(multiversionedConstraintInvocationId, 1);
      assertTrue(expectSuccessfulExpansion(currentSeqId, currentSimulation, force).isEmpty());
      assertTrue(expectSuccessfulExpansion(initialSimSeqId, initialSimulation, force).isEmpty());
    }

    /**
     * Reordering the arguments of a constraint does NOT cause a constraint spec mismatch.
     *
     * Expansion will always succeed in this case.
     */
    @DisplayName("spec matches when constraint args reordered")
    @ParameterizedTest(name = "force flag is {0}")
    @NullSource
    @ValueSource(booleans = {false, true})
    void constraintArgsReordered(Boolean force) throws IOException {
      // Add an invocation of a constraint with multiple arguments to the plan.
      final var argConstraint = hasura.insertPlanConstraint(planId, fruitThresholdConstraintId);
      hasura.updateConstraintArguments(argConstraint, Json.createObjectBuilder()
                                                          .add("lowerBound", 1)
                                                          .add("upperBound", 5)
                                                          .build());
      // Check constraints again
      expectSuccessfulConstraints(planId, currentSimulation);

      // Reorder the constraint arguments (but do NOT change the value)
      hasura.updateConstraintArguments(argConstraint, Json.createObjectBuilder()
                                                          .add("upperBound", 5)
                                                          .add("lowerBound", 1)
                                                          .build());
      // Expansion should pass
      assertTrue(expectSuccessfulExpansion(currentSeqId, currentSimulation, force).isEmpty());
      assertTrue(expectSuccessfulExpansion(initialSimSeqId, initialSimulation, force).isEmpty());
    }

    /**
     * Removing a disabled constraint after constraints were checked does NOT cause a constraint spec mismatch
     *
     * Expansion will always pass in this case.
     */
    @ParameterizedTest(name = "force flag is {0}")
    @NullSource
    @ValueSource(booleans = {false, true})
    void disabledConstraintRemoved(Boolean force) throws IOException {
      hasura.deleteConstraintInvocationPlanSpec(errorConstraintInvocationId);

      assertTrue(expectSuccessfulExpansion(currentSeqId, currentSimulation, force).isEmpty());
      assertTrue(expectSuccessfulExpansion(initialSimSeqId, initialSimulation, force).isEmpty());
    }
    //endregion

    //region Extra Constraints Checked
    /**
     * A previous enabled constraint was disabled after constraints were checked.
     *
     * Expansion will always pass in this case.
     */
    @ParameterizedTest(name = "force flag is {0}")
    @NullSource
    @ValueSource(booleans = {false, true})
    void enabledConstraintDisabled(Boolean force) throws IOException {
      hasura.updatePlanConstraintSpecEnabled(multiversionedConstraintInvocationId, false);
      assertTrue(expectSuccessfulExpansion(currentSeqId, currentSimulation, force).isEmpty());
      assertTrue(expectSuccessfulExpansion(initialSimSeqId, initialSimulation, force).isEmpty());
    }

    /**
     * An enabled constraint was removed from the spec after constraints were checked.
     *
     * Expansion will always pass in this case.
     */
    @ParameterizedTest(name = "force flag is {0}")
    @NullSource
    @ValueSource(booleans = {false, true})
    void enabledConstraintRemoved(Boolean force) throws IOException {
      hasura.deleteConstraintInvocationPlanSpec(multiversionedConstraintInvocationId);
      assertTrue(expectSuccessfulExpansion(currentSeqId, currentSimulation, force).isEmpty());
      assertTrue(expectSuccessfulExpansion(initialSimSeqId, initialSimulation, force).isEmpty());
    }
    //endregion
  }
}
