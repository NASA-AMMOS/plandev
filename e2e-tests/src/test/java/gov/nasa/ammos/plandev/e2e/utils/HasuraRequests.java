package gov.nasa.ammos.plandev.e2e.utils;

import com.microsoft.playwright.APIRequest;
import com.microsoft.playwright.APIRequestContext;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.TimeoutError;
import com.microsoft.playwright.options.RequestOptions;
import gov.nasa.ammos.plandev.e2e.types.*;
import gov.nasa.ammos.plandev.e2e.types.sequencing.ExpandedTemplate;
import gov.nasa.ammos.plandev.e2e.types.sequencing.TemplateExpansionRequest;
import gov.nasa.ammos.plandev.e2e.types.workspaces.HasuraRequestFailure;
import org.apache.commons.lang3.tuple.Pair;

import javax.json.Json;
import javax.json.JsonArray;
import javax.json.JsonArrayBuilder;
import javax.json.JsonObjectBuilder;
import javax.json.JsonValue;
import javax.json.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Hasura API request functions
 */
public class HasuraRequests implements AutoCloseable {
  private static final String hasuraAdminSecret = System.getenv("HASURA_GRAPHQL_ADMIN_SECRET");
  private static final Map<String, String> defaultHeaders = Map.of("x-hasura-role", "aerie_admin", "x-hasura-user-id", "Aerie Legacy");
  private static final Map<String, String> hasuraAdminHeader = Map.of("x-hasura-role", "admin");

  private final APIRequestContext request;

  public HasuraRequests(Playwright playwright) {
    request = playwright.request().newContext(
            new APIRequest.NewContextOptions()
                    .setBaseURL(BaseURL.HASURA.url));
  }

  @Override
  public void close(){
    request.dispose();
  }

  /**
   * Make a request to Hasura as the `Aerie Legacy` user using the role `aerie_admin`
   * @param query the GQL query or mutation to be executed
   * @param variables a JsonObject containing the query variables for the query
   * @return a JsonObject containing the response from Hasura
   * @throws IOException if the response status is not 200
   */
  private JsonObject makeRequest(GQL query, JsonObject variables)
  throws IOException {
    return makeRequest( query, variables, defaultHeaders);
  }

  /**
   * Make a request to Hasura using custom headers
   * @param query the GQL query or mutation to be executed
   * @param variables a JsonObject containing the query variables for the query
   * @param headers a Map containing the custom headers
   * @return a JsonObject containing the response from Hasura
   * @throws IOException if the response status is not 200
   */
  private JsonObject makeRequest(
      GQL query,
      JsonObject variables,
      Map<String, String> headers
  ) throws IOException
  {
    // Build Payload
    final String data = Json.createObjectBuilder()
                            .add("query", query.query)
                            .add("variables", variables)
                            .build()
                            .toString(); // Payloads must be JSON Strings and not JSON Objects

    // Set Up Request
    final RequestOptions options = RequestOptions.create()
                                                 .setData(data)
                                                 .setHeader("x-hasura-admin-secret", hasuraAdminSecret);
    headers.forEach(options::setHeader);

    final var response = request.post("/v1/graphql", options);

    // Process Response
    if (!response.ok()) {
      throw new IOException(response.statusText());
    }

    final var bodyJson = RequestBodyHelper.getBody(response);
    if (bodyJson.containsKey("errors")) {
      System.err.println("Errors in response: \n" + bodyJson.get("errors"));
      throw new HasuraRequestFailure(bodyJson.getJsonArray("errors"));
    }
    return bodyJson.getJsonObject("data");
  }

  //region Records
  public record ExternalEvent(String key, String event_type_name, String source_key, String derivation_group_name, String start_time, String duration, JsonObject attributes) {}
  public record ExternalSource(String key, String source_type_name, String derivation_group_name, String valid_at, String start_time, String end_time, String created_at, JsonObject attributes){}
  //endregion Records

  //region Mission Model
  public int createMissionModel(int jarId, String name, String mission, String version)
  throws IOException
  {
    final var insertModelBuilder = Json.createObjectBuilder()
                                     .add("definition_file_id", jarId)
                                     .add("name", name)
                                     .add("mission", mission)
                                     .add("version", version);
    final var variables = Json.createObjectBuilder().add("model", insertModelBuilder).build();
    final var data = makeRequest(GQL.CREATE_MISSION_MODEL, variables).getJsonObject("insert_mission_model_one");
    final int modelId = data.getInt("id");

    // Wait for all events associated with model upload to finish
    // Necessary for TS compilation
    awaitModelEventLogs(modelId);
    return modelId;
  }

  public void deleteMissionModel(int id) throws IOException {
    makeRequest(GQL.DELETE_MISSION_MODEL, Json.createObjectBuilder().add("id", id).build());
  }

  public void setModelExecutability(int modelId, boolean executable) throws IOException {
   final var variables = Json.createObjectBuilder()
                             .add("modelId", modelId)
                             .add("executable", executable)
                             .build();
   // Only the Hasura Admin may update this field
   makeRequest(GQL.UPDATE_MODEL_EXECUTABLE, variables, hasuraAdminHeader);
  }

  public EffectiveModelArguments getEffectiveModelArguments(
      int modelId,
      JsonObject modelArgs
  ) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("modelId", modelId)
                              .add("modelArgs", modelArgs)
                              .build();
    final var results = makeRequest(GQL.GET_EFFECTIVE_MODEL_ARGUMENTS, variables)
        .getJsonObject("getModelEffectiveArguments");
    return EffectiveModelArguments.fromJSON(results);
  }

  public List<ResourceType> getResourceTypes(int missionModelId) throws IOException {
    final var variables = Json.createObjectBuilder().add("missionModelId", missionModelId).build();
    final var data = makeRequest(GQL.GET_RESOURCE_TYPES, variables);
    return data.getJsonArray("resource_type").getValuesAs(ResourceType::fromJSON);
  }

  public List<ActivityType> getActivityTypes(int missionModelId) throws IOException {
    final var variables = Json.createObjectBuilder().add("missionModelId", missionModelId).build();
    final var data = makeRequest(GQL.GET_ACTIVITY_TYPES, variables);
    return data.getJsonArray("activity_type").getValuesAs(ActivityType::fromJSON);
  }

  /**
   * Get the Hasura Event Logs for the mission model with a timeout of 30 seconds.
   * @param modelId the mission model to get logs for
   */
  public ModelEventLogs awaitModelEventLogs(int modelId) throws IOException {
    return awaitModelEventLogs(modelId, 30);
  }

  /**
   * Get the Hasura Event Logs for the mission model.
   * @param modelId the mission model to get logs for
   * @param timeout the amount of time to wait for at least one log of each type
   */
  public ModelEventLogs awaitModelEventLogs(int modelId, int timeout) throws IOException {
    final var variables = Json.createObjectBuilder().add("modelId", modelId).build();

    for(int i = 0; i < timeout; ++i){
      final var logs = ModelEventLogs.fromJSON(makeRequest(GQL.GET_MODEL_EVENT_LOGS, variables)
                                                   .getJsonObject("mission_model"));

      if(logs.refreshActivityTypesLogs().getLast().pending() ||
         logs.refreshModelParamsLogs().getLast().pending() ||
         logs.refreshResourceTypesLogs().getLast().pending()) {
        try {
          Thread.sleep(1000); // 1s
        } catch (InterruptedException e) {
          throw new RuntimeException(e);
        }
      } else {
        return logs;
      }
    }
    throw new TimeoutError("One or more mission model Hausra events did not return after " + timeout + " seconds");
  }
  //endregion

  //region Plan
  public int createPlan(int modelId, String name, String duration, String startTime) throws IOException {
    return createPlan(modelId, name, duration, startTime, defaultHeaders);
  }

  public int createPlan(
      int modelId,
      String name,
      String duration,
      String startTime,
      Map<String, String> headers)
  throws IOException {
    final var insertPlanBuilder = Json.createObjectBuilder()
            .add("model_id", modelId)
            .add("name", name)
            .add("duration", duration)
            .add("start_time", startTime);
    final var variables = Json.createObjectBuilder().add("plan", insertPlanBuilder).build();
    return makeRequest(GQL.CREATE_PLAN, variables, headers).getJsonObject("insert_plan_one").getInt("id");
  }

  /**
   * Upload and extract a simple v3 plan.json using a given plan name
   * @param name The name to use for the uploaded Plan
   */
  public PlanImportRequest importPlan(GatewayRequests gateway, String name) throws IOException {
    return importPlan(gateway, name, Path.of("v3", "plan-transfer-v3.json"));
  }

  /**
   * Upload and extract a plan.json with attached model information.
   * @param jsonPath Path to JSON file, relative to the "resources/planJsons" folder
   * @param name The name to use for the uploaded Plan
   * @return The Request Information for the extraction
   */
  public PlanImportRequest importPlan(GatewayRequests gateway, String name, Path jsonPath) throws IOException {
    final var rq = gateway.uploadJsonModel(jsonPath, name);
    awaitPlanImport(rq.requestId());
    return rq;
  }

  public PlanImportResponse getPlanImportRequest(int requestId) throws IOException {
    final var variables = Json.createObjectBuilder().add("id", requestId).build();
    return PlanImportResponse.fromJSON(makeRequest(GQL.GET_PLAN_IMPORT_REQUEST, variables).getJsonObject("importRequest"));
  }

  public void awaitPlanImport(int requestId) throws IOException {
    awaitPlanImport(requestId, 30);
  }

  public void awaitPlanImport(int requestId, int timeout) throws IOException {
    for(int i = 0; i < timeout; ++i){
      final var response = getPlanImportRequest(requestId);
      switch (response.status()) {
        case "complete" -> {
          return;
        }
        case "failed" -> fail("Plan Import returned bad status " + response.status() + " with reason " + response.reason());
        default -> {
          try {
            Thread.sleep(1000); // 1s
          } catch (InterruptedException e) {
            throw new RuntimeException(e);
          }
        }
      }
    }
    throw new TimeoutError("Plan Import timed out after " + timeout + " seconds");
  }

  public Plan getPlan(int planId) throws IOException {
    final var variables = Json.createObjectBuilder().add("id", planId).build();
    final var plan = makeRequest(GQL.GET_PLAN, variables).getJsonObject("plan");
    return Plan.fromJSON(plan);
  }

  public int getPlanRevision(int planId) throws IOException {
    final var variables = Json.createObjectBuilder().add("id", planId).build();
    return makeRequest(GQL.GET_PLAN_REVISION, variables).getJsonObject("plan").getInt("revision");
  }

  public void deletePlan(int planId) throws IOException {
    final var variables = Json.createObjectBuilder().add("id", planId).build();
    makeRequest(GQL.DELETE_PLAN, variables);
  }

  public void setPlanReadOnly(int planId, boolean readOnly) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("planId", planId)
                              .add("readOnly", readOnly)
                              .build();
    // Only the Hasura Admin can update this column freely
    makeRequest(GQL.UPDATE_PLAN_READONLY, variables, hasuraAdminHeader);
  }

  public int insertActivityDirective(int planId, String type, String startOffset, JsonObject arguments, JsonObjectBuilder ...extraArgs) throws IOException {
    final var insertActivityBuilder = Json.createObjectBuilder()
                                          .add("plan_id", planId)
                                          .add("type", type)
                                          .add("start_offset", startOffset)
                                          .add("arguments", arguments);
    for (final var extraArg : extraArgs) {
      insertActivityBuilder.addAll(extraArg);
    }
    final var variables = Json.createObjectBuilder().add("activityDirectiveInsertInput", insertActivityBuilder).build();
    return makeRequest(GQL.CREATE_ACTIVITY_DIRECTIVE, variables).getJsonObject("createActivityDirective").getInt("id");
  }

  public void insertActivityInstance(int datasetId, int directiveId, String type, String startOffset, String duration, JsonObject arguments) throws IOException {
    final var insertActivityBuilder = Json.createObjectBuilder()
        .add("span_id", directiveId)
        .add("dataset_id", datasetId)
        .add("type", type)
        .add("start_offset", startOffset)
        .add("duration", duration)
        .add(
            "attributes",
            Json.createObjectBuilder()
                .add("arguments", arguments)
                .add("directiveId", directiveId)
                .add("computedAttributes", Json.createObjectBuilder())
        );
    final var variables = Json.createObjectBuilder().add("span", insertActivityBuilder).build();
    makeRequest(GQL.INSERT_SPAN, variables, hasuraAdminHeader);
  }

  public void updateActivityDirectiveArguments(int planId, int activityId, JsonObject arguments) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("plan_id", planId)
                              .add("id", activityId)
                              .add("arguments", arguments)
                              .build();

    makeRequest(GQL.UPDATE_ACTIVITY_DIRECTIVE_ARGUMENTS, variables);
  }

  public void deleteActivity(int planId, int activityId) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("plan_id", planId)
                              .add("id", activityId)
                              .build();
    makeRequest(GQL.DELETE_ACTIVITY_DIRECTIVE, variables);
  }

  public EffectiveActivityArguments getEffectiveActivityArguments(
      int modelId,
      String activityType,
      JsonObject activityArguments
  ) throws IOException {
    final var effectiveArgs =  getEffectiveActivityArgumentsBulk(modelId, List.of(Pair.of(activityType, activityArguments)));
    assert(effectiveArgs.size() == 1);
    return effectiveArgs.get(0);
  }


  public List<EffectiveProceduralArguments> getEffectiveProceduralGoalsArgumentsBulk(
      List<Pair<Integer, JsonObject>> proceduralGoalIds
  ) throws IOException {
    final var proceduresBuilder = Json.createArrayBuilder();
    proceduralGoalIds.forEach(goal -> proceduresBuilder.add(Json.createObjectBuilder()
                                                         .add("id", goal.getLeft())
                                                         .add("revision", 0)
                                                         .add("arguments", goal.getRight())));
    final var variables = Json.createObjectBuilder()
                              .add("arguments", proceduresBuilder.build())
                              .build();
    return makeRequest(GQL.GET_EFFECTIVE_PROCEDURAL_GOALS_ARGUMENTS_BULK, variables)
        .getJsonArray("getSchedulingProcedureEffectiveArgumentsBulk")
        .getValuesAs(EffectiveProceduralArguments::fromJSON);
  }


  public List<EffectiveProceduralArguments> getEffectiveProceduralConstraintsArgumentsBulk(
      List<Pair<Integer, JsonObject>> proceduralGoalIds
  ) throws IOException {
    final var proceduresBuilder = Json.createArrayBuilder();
    proceduralGoalIds.forEach(goal -> proceduresBuilder.add(Json.createObjectBuilder()
                                                                .add("id", goal.getLeft())
                                                                .add("revision", 0)
                                                                .add("arguments", goal.getRight())));
    final var variables = Json.createObjectBuilder()
                              .add("arguments", proceduresBuilder.build())
                              .build();
    return makeRequest(GQL.GET_EFFECTIVE_PROCEDURAL_CONSTRAINTS_ARGUMENTS_BULK, variables)
        .getJsonArray("getConstraintProcedureEffectiveArgumentsBulk")
        .getValuesAs(EffectiveProceduralArguments::fromJSON);
  }

  public List<EffectiveActivityArguments> getEffectiveActivityArgumentsBulk(
      int modelId,
      List<Pair<String, JsonObject>> activities
  ) throws IOException {
    final var activitiesBuilder = Json.createArrayBuilder();
    activities.forEach(pair -> activitiesBuilder.add(Json.createObjectBuilder()
                                                            .add("activityTypeName", pair.getLeft())
                                                            .add("activityArguments", pair.getRight())));
    final var variables = Json.createObjectBuilder()
                              .add("modelId", modelId)
                              .add("activities", activitiesBuilder)
                              .build();
    return makeRequest(GQL.GET_EFFECTIVE_ACTIVITY_ARGUMENTS_BULK, variables)
        .getJsonArray("getActivityEffectiveArgumentsBulk")
        .getValuesAs(EffectiveActivityArguments::fromJSON);
  }

  public Map<Long, ActivityValidation> getActivityValidations(final int planId) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("planId", planId)
                              .build();
    final JsonArray response = makeRequest(GQL.GET_ACTIVITY_VALIDATIONS, variables)
        .getJsonArray("activity_directive_validations");
    final var res = new HashMap<Long, ActivityValidation>();
    for (final var object : response) {
      res.put(
          (long) object.asJsonObject().getInt("directive_id"),
          ActivityValidation.fromJSON(object.asJsonObject()));
    }
    return res;
  }
  //endregion

  //region Simulation
  private SimulationResponse simulate(int planId) throws IOException {
    final var variables = Json.createObjectBuilder().add("plan_id", planId).build();
    return SimulationResponse.fromJSON(makeRequest(GQL.SIMULATE, variables).getJsonObject("simulate"));
  }

  private SimulationResponse simulateForce(int planId, Boolean force) throws IOException {
    final var variables = Json.createObjectBuilder().add("plan_id", planId);
    if (force == null) {
      variables.add("force", JsonValue.NULL);
    } else {
      variables.add("force", force);
    }
    return SimulationResponse.fromJSON(makeRequest(GQL.SIMULATE_FORCE, variables.build()).getJsonObject("simulate"));
  }

  private SimulationDataset cancelSimulation(int simDatasetId, int timeout) throws IOException {
    final var variables = Json.createObjectBuilder().add("id", simDatasetId).build();
    makeRequest(GQL.CANCEL_SIMULATION, variables);
    for(int i = 0; i < timeout; ++i){
      try {
        Thread.sleep(1000); //1s
      } catch (InterruptedException ex) {throw new RuntimeException(ex);}
      final var response = getSimulationDataset(simDatasetId);
      // If reason is present, that means that the simulation results have posted
      // and we are not just seeing the side effects of `GQL.CANCEL_SIMULATION`
      if(response.canceled() && response.reason().isPresent()) return response;
    }
    throw new TimeoutError("Canceling simulation timed out after " + timeout + " seconds");
  }

  /**
   * Simulate the specified plan with a timeout of 30 seconds
   */
  public SimulationResponse awaitSimulation(int planId) throws IOException {
    return awaitSimulation(planId, 30);
  }

  /**
   * Simulate the specified plan with a set timeout
   * @param planId the plan to simulate
   * @param timeout the length of the timeout, in seconds
   */
  public SimulationResponse awaitSimulation(int planId, int timeout) throws IOException {
    for(int i = 0; i < timeout; ++i){
      final var response = simulate(planId);
        switch (response.status()) {
          case "pending", "incomplete" -> {
            try {
              Thread.sleep(1000); // 1s
            } catch (InterruptedException e) {
              throw new RuntimeException(e);
            }
          }
          case "complete" -> {
            return response;
          }
          default -> fail("Simulation returned bad status " + response.status() + " with reason " +response.reason());
        }
    }
    throw new TimeoutError("Simulation timed out after " + timeout + " seconds");
  }

  /**
   * Simulate the specified plan, potentially forcibly, with a timeout of 30 seconds
   * @param planId the plan to simulate
   * @param force whether to forcibly resimulate in the event of an existing dataset.
   */
  public SimulationResponse awaitSimulation(int planId, Boolean force) throws IOException {
    return awaitSimulation(planId, force, 30);
  }

  /**
   * Simulate the specified plan, potentially forcibly, with a set timeout
   * @param planId the plan to simulate
   * @param force whether to forcibly resimulate in the event of an existing dataset.
   * @param timeout the length of the timeout, in seconds
   */
  public SimulationResponse awaitSimulation(int planId, Boolean force, int timeout) throws IOException {
    for (int i = 0; i < timeout; ++i) {
      final SimulationResponse response;
      // Only use force on the initial request to avoid an infinite loop of making new sim requests
      if (i == 0) {
        response = simulateForce(planId, force);
      } else {
        response = simulate(planId);
      }
      switch (response.status()) {
        case "pending", "incomplete" -> {
          try {
            Thread.sleep(1000); // 1s
          } catch (InterruptedException e) {
            throw new RuntimeException(e);
          }
        }
        case "complete" -> {
          return response;
        }
        default -> fail("Simulation returned bad status " + response.status() + " with reason " + response.reason());
      }
    }
    throw new TimeoutError("Simulation timed out after " + timeout + " seconds");
  }

  /**
   * Start and immediately cancel a simulation with a timeout of 30 seconds
   * @param planId the plan to simulate
   */
  public SimulationDataset cancelingSimulation(int planId) throws IOException {
    return cancelingSimulation(planId, 30);
  }

  /**
   * Start and immediately cancel a simulation with a set timeout
   * @param planId the plan to simulate
   * @param timeout the length of the timeout, in seconds
   */
  public SimulationDataset cancelingSimulation(int planId, int timeout) throws IOException {
    for(int i = 0; i < timeout; ++i){
      final var response = simulate(planId);
        switch (response.status()) {
          case "pending" -> {
            try {
              Thread.sleep(1000); // 1s
            } catch (InterruptedException e) {
              throw new RuntimeException(e);
            }
          }
          case "incomplete" -> {
            try {
              Thread.sleep(1000); // 1s to give the simulation time to do some work
            } catch (InterruptedException e) {
              throw new RuntimeException(e);
            }
            return cancelSimulation(response.simDatasetId(), timeout-i);
          }
          case "complete" -> fail("Simulation completed before it could be canceled");
          default -> fail("Simulation returned bad status " + response.status() + " with reason " +response.reason());
        }
    }
    throw new TimeoutError("Simulation timed out after " + timeout + " seconds");
  }

    /**
   * Simulate the specified plan with a timeout of 30 seconds.
   * Used when the simulation is expected to fail.
   */
  public SimulationResponse awaitFailingSimulation(int planId) throws IOException {
    return awaitFailingSimulation(planId, 30);
  }

  /**
   * Simulate the specified plan with a set timeout.
   * Used when the simulation is expected to fail.
   *
   * @param planId the plan to simulate
   * @param timeout the length of the timeout, in seconds
   */
  public SimulationResponse awaitFailingSimulation(int planId, int timeout) throws IOException {
    for(int i = 0; i < timeout; ++i){
      final var response = simulate(planId);
        switch (response.status()) {
          case "pending", "incomplete" -> {
            try {
              Thread.sleep(1000); // 1s
            } catch (InterruptedException e) {
              throw new RuntimeException(e);
            }
          }
          case "failed" -> {
            return response;
          }
          default -> fail("Simulation returned bad status " + response.status() + " with reason " +response.reason());
        }
    }
    throw new TimeoutError("Simulation timed out after " + timeout + " seconds");
  }

  public int getSimulationId(int planId) throws IOException {
    final var variables = Json.createObjectBuilder().add("plan_id", planId).build();
    return makeRequest(GQL.GET_SIMULATION_ID, variables).getJsonArray("simulation").getJsonObject(0).getInt("id");
  }

  public SimulationConfiguration getSimConfig(int planId) throws IOException {
    final var variables = Json.createObjectBuilder().add("planId", planId).build();
    final var simConfig = makeRequest(GQL.GET_SIMULATION_CONFIGURATION, variables).getJsonArray("sim_config");
    assertEquals(1, simConfig.size());
    return SimulationConfiguration.fromJSON(simConfig.getJsonObject(0));
  }

  public int insertAndAssociateSimTemplate(int modelId, String description, JsonObject arguments, int simConfigId)
  throws IOException
  {
    final var insertSimTemplateBuilder = Json.createObjectBuilder()
                                             .add("model_id", modelId)
                                             .add("description", description)
                                             .add("arguments", arguments);
    final var insertVariables = Json.createObjectBuilder().add("simulationTemplate", insertSimTemplateBuilder).build();
    final var templateId = makeRequest(GQL.INSERT_SIMULATION_TEMPLATE, insertVariables)
        .getJsonObject("template")
        .getInt("id");

    final var assignVariables = Json.createObjectBuilder()
                                    .add("simulation_id", simConfigId)
                                    .add("simulation_template_id", templateId)
                                    .build();
    makeRequest(GQL.ASSIGN_TEMPLATE_TO_SIMULATION, assignVariables);
    return templateId;
  }

  public void deleteSimTemplate(int templateId) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("templateId", templateId)
                              .build();
    makeRequest(GQL.DELETE_SIMULATION_PRESET, variables);
  }

  public void updateSimArguments(int planId, JsonObject arguments) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("plan_id", planId)
                              .add("arguments", arguments)
                              .build();
    makeRequest(GQL.UPDATE_SIMULATION_ARGUMENTS, variables);
  }

  public void updateSimBounds(int planId, String simStartTime, String simEndTime) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("plan_id", planId)
                              .add("simulation_start_time", simStartTime)
                              .add("simulation_end_time", simEndTime)
                              .build();
    makeRequest(GQL.UPDATE_SIMULATION_BOUNDS, variables);
  }

  /**
   * Set a simulation dataset to a particular status.
   * Note that setting the status to 'pending' will not cause the simulation to be rerun,
   * as the workers are only notified about new simulation requests.
   */
  public void setSimStatus(int simulationDatasetId, SimulationDataset.SimulationStatus status) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("simulationDatasetId", simulationDatasetId)
                              .add("status", status.name())
                              .build();
    // Only the Hasura Admin can change a simulation's status
    makeRequest(GQL.UPDATE_SIMULATION_STATUS, variables, hasuraAdminHeader);
  }

  /**
   * Marks a simulation dataset as canceled.
   * Note that this function just sets the DB flag and neither expects the Simulation Workers to stop nor awaits the simulation results.
   * If you want to properly run and cancel a simulation, use {@link #cancelingSimulation}.
   * If you want to properly cancel a running sim and await results, use {@link #cancelSimulation}.
   */
  public void markSimCanceled(int simulationDatasetId) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("id", simulationDatasetId)
                              .build();
    makeRequest(GQL.CANCEL_SIMULATION, variables);
  }
  //endregion

  //region Scheduling
  private SchedulingResponse schedule(int schedulingSpecId) throws IOException {
    final var variables = Json.createObjectBuilder().add("specificationId", schedulingSpecId).build();
    final var data = makeRequest(GQL.SCHEDULE, variables).getJsonObject("schedule");
    return SchedulingResponse.fromJSON(data);
  }

  private SchedulingRequest cancelSchedulingRun(int analysisId, int timeout) throws IOException {
    final var variables = Json.createObjectBuilder().add("analysis_id", analysisId).build();
    makeRequest(GQL.CANCEL_SCHEDULING, variables);
    for(int i = 0; i <timeout; ++i) {
      try {
        Thread.sleep(1000); //1s
      } catch (InterruptedException ex) {throw new RuntimeException(ex);}
      final var response = getSchedulingRequest(analysisId);
      // If reason is present, that means that the scheduler has posted
      // and we are not just seeing the side effects of `GQL.CANCEL_SCHEDULING`
      if(response.canceled() && response.reason().isPresent()) return response;
    }
    throw new TimeoutError("Canceling scheduling timed out after " + timeout + " seconds");
  }

  private SchedulingRequest getSchedulingRequest(int analysisId) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("analysisId", analysisId)
                              .build();
    final var data = makeRequest(GQL.GET_SCHEDULING_REQUEST, variables).getJsonObject("scheduling_request_by_pk");
    return SchedulingRequest.fromJSON(data);
  }


  /**
   * Run scheduling on the specified scheduling specification with a timeout of 30 seconds
   */
  public SchedulingResponse awaitScheduling(int schedulingSpecId) throws IOException {
    return awaitScheduling(schedulingSpecId, 30);
  }

  /**
   * Run scheduling on the specified scheduling specification with a timeout of 30 seconds
   * @param timeout the length of the timeout, in seconds
   */
  public SchedulingResponse awaitScheduling(int schedulingSpecId, int timeout) throws IOException {
    for(int i = 0; i < timeout; ++i){
      final var response = schedule(schedulingSpecId);
        switch (response.status()) {
          case "pending", "incomplete" -> {
            try {
              Thread.sleep(1000); // 1s
            } catch (InterruptedException e) {
              throw new RuntimeException(e);
            }
          }
          case "complete" -> {
            return response;
          }
          default -> fail("Scheduling returned bad status " + response.status() + " with reason " +response.reason());
        }
    }
    throw new TimeoutError("Scheduling timed out after " + timeout + " seconds");
  }

  /**
   * Run scheduling on the specified scheduling specification with a timeout of 30 seconds
   * Used when the scheduling run is expected to fail.
   */
  public SchedulingResponse awaitFailingScheduling(int schedulingSpecId) throws IOException {
    return awaitFailingScheduling(schedulingSpecId, 30);
  }

  /**
   * Run scheduling on the specified scheduling specification
   * Used when the scheduling run is expected to fail.
   */
  public SchedulingResponse awaitFailingScheduling(int schedulingSpecId, int timeout) throws IOException {
    for(int i = 0; i < timeout; ++i){
      final var response = schedule(schedulingSpecId);
      switch (response.status()) {
        case "pending", "incomplete" -> {
          try {
            Thread.sleep(1000); // 1s
          } catch (InterruptedException e) {
            throw new RuntimeException(e);
          }
        }
        case "failed" -> {
          return response;
        }
        default -> fail("Scheduling returned bad status " + response.status() + " with reason " +response.reason());
      }
    }
    throw new TimeoutError("Scheduling timed out after " + timeout + " seconds");
  }

  /**
   * Start and immediately cancel a scheduling run with a timeout of 30 seconds
   * @param schedulingSpecId the scheduling specification to use
   *
   */
  public SchedulingRequest cancelingScheduling(int schedulingSpecId) throws IOException {
    return cancelingScheduling(schedulingSpecId, 30);
  }

  /**
   * Start and immediately cancel a scheduling run with a set timeout
   * @param schedulingSpecId the scheduling specification to use
   * @param timeout the length of the timeout, in seconds
   */
  public SchedulingRequest cancelingScheduling(int schedulingSpecId, int timeout) throws IOException {
    for(int i = 0; i < timeout; ++i) {
      final var response = schedule(schedulingSpecId);
      switch (response.status()) {
        case "pending" -> {
          try {
            Thread.sleep(1000); //1s
          } catch (InterruptedException e) {
            throw new RuntimeException(e);
          }
        }
        case "incomplete" -> {
          return cancelSchedulingRun(response.analysisId(), timeout - i);
        }
        case "complete" -> fail("Scheduling completed before it could be canceled");
        default -> fail("Scheduling returned bad status " + response.status() + " with reason " +response.reason());
      }
    }
    throw new TimeoutError("Scheduling timed out after " + timeout + " seconds");
  }

  public void deleteSchedulingGoal(int goalId) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("goalId", goalId)
                              .build();
    makeRequest(GQL.DELETE_SCHEDULING_GOAL, variables);
  }

  public int getSchedulingSpecId(int planId) throws IOException {
    final var variables = Json.createObjectBuilder().add("planId", planId).build();
    final var spec = makeRequest(GQL.GET_SCHEDULING_SPECIFICATION_ID, variables).getJsonArray("scheduling_spec");
    assertEquals(1, spec.size());
    return spec.getJsonObject(0).getInt("id");
  }

  public List<Integer> getSchedulingSpecGoalIds(int specId) throws IOException {
    final var vars = Json.createObjectBuilder().add("specId", specId).build();
    final var goals = makeRequest(GQL.GET_SCHEDULING_SPECIFICATION_GOALS, vars).getJsonArray("goals");

    return goals.stream().map(e -> e.asJsonObject().getInt("goal_id")).toList();
  }

  public void updatePlanRevisionSchedulingSpec(int planId) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("planId", planId)
                              .add("planRev", getPlanRevision(planId))
                              .build();
    makeRequest(GQL.UPDATE_SCHEDULING_SPECIFICATION_PLAN_REVISION, variables);
  }

  public GoalInvocationId createSchedulingSpecProcedure(
      String name,
      int jarId,
      int specificationId,
      int priority
  ) throws IOException {
    return createSchedulingSpecProcedure(name, jarId, specificationId, priority, true);
  }

  public ConstraintInvocationId createConstraintSpecProcedure(
      String name,
      int jarId,
      int planId
  ) throws IOException {
    final var specGoalBuilder = Json.createObjectBuilder()
                                    .add("constraint_metadata",
                                         Json.createObjectBuilder()
                                             .add("data",
                                                  Json.createObjectBuilder()
                                                      .add("name", name)
                                                      .add("description", "")
                                                      .add("versions",
                                                           Json.createObjectBuilder()
                                                               .add("data",
                                                                    Json.createArrayBuilder()
                                                                        .add(Json.createObjectBuilder()
                                                                                 .add("type", "JAR")
                                                                                 .add("uploaded_jar_id", jarId)
                                                                        )))))
                                    .add("plan_id", planId);
    final var variables = Json.createObjectBuilder().add("constraint", specGoalBuilder).build();
    final var resp =  makeRequest(GQL.INSERT_PLAN_SPEC_CONSTRAINT, variables)
        .getJsonObject("constraint");
    return new ConstraintInvocationId(
        resp.getInt("constraint_id"),
        resp.getInt("invocation_id")
    );
  }

  public GoalInvocationId createSchedulingSpecProcedure(
      String name,
      int jarId,
      int specificationId,
      int priority,
      boolean simulateAfter
  ) throws IOException {
    final var specGoalBuilder = Json.createObjectBuilder()
                                    .add("goal_metadata",
                                         Json.createObjectBuilder()
                                             .add("data",
                                                  Json.createObjectBuilder()
                                                      .add("name", name)
                                                      .add("description", "")
                                                      .add("versions",
                                                           Json.createObjectBuilder()
                                                               .add("data",
                                                                    Json.createArrayBuilder()
                                                                        .add(Json.createObjectBuilder()
                                                                                 .add("type", "JAR")
                                                                                 .add("uploaded_jar_id", jarId)
                                                                        )))))
                                    .add("specification_id", specificationId)
                                    .add("priority", priority)
                                    .add("simulate_after", simulateAfter);
    final var variables = Json.createObjectBuilder().add("spec_goal", specGoalBuilder).build();
    final var resp =  makeRequest(GQL.CREATE_SCHEDULING_SPEC_GOAL, variables)
        .getJsonObject("insert_scheduling_specification_goals_one");

    return GoalInvocationId.fromJSON(resp);
  }

  public GoalInvocationId insertGoalInvocation(int goalId, int specificationId) throws IOException {
    final var variables = Json.createObjectBuilder()
                                    .add("goal_id", goalId)
                                    .add("specification_id", specificationId)
                                    .build();

    final var resp = makeRequest(GQL.CREATE_SCHEDULING_SPEC_GOAL_INVOCATION, variables)
        .getJsonObject("insert_scheduling_specification_goals_one");

    return GoalInvocationId.fromJSON(resp);
  }

  public GoalInvocationId createSchedulingSpecGoal(
      String name,
      String definition,
      int specificationId,
      int priority
  ) throws IOException {
    return createSchedulingSpecGoal(name, definition, "", specificationId, priority);
  }

  public GoalInvocationId createSchedulingSpecGoal(
      String name,
      String definition,
      String description,
      int specificationId,
      int priority
  ) throws IOException
  {
    return createSchedulingSpecGoal(name, definition, description, specificationId, priority, true);
  }

  public GoalInvocationId createSchedulingSpecGoal(
      String name,
      String definition,
      String description,
      int specificationId,
      int priority,
      boolean simulateAfter
  ) throws IOException {
    final var specGoalBuilder = Json.createObjectBuilder()
                                    .add("goal_metadata",
                                         Json.createObjectBuilder()
                                             .add("data",
                                                  Json.createObjectBuilder()
                                                      .add("name", name)
                                                      .add("description", description)
                                                      .add("versions",
                                                           Json.createObjectBuilder()
                                                               .add("data",
                                                                    Json.createArrayBuilder()
                                                                        .add(Json.createObjectBuilder()
                                                                                 .add("definition", definition))))))
                                    .add("specification_id", specificationId)
                                    .add("simulate_after", simulateAfter)
                                    .add("priority", priority);
    final var variables = Json.createObjectBuilder().add("spec_goal", specGoalBuilder).build();
    final var resp =  makeRequest(GQL.CREATE_SCHEDULING_SPEC_GOAL, variables)
            .getJsonObject("insert_scheduling_specification_goals_one");

    return GoalInvocationId.fromJSON(resp);
  }

  public int updateGoalDefinition(int goalId, String definition) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("goal_id", goalId)
                              .add("definition", definition)
                              .build();
    return makeRequest(GQL.UPDATE_GOAL_DEFINITION, variables).getJsonObject("definition").getInt("revision");
  }

  public void updateSchedulingSpecGoalArguments(int invocationId, JsonObject arguments) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("goal_invocation_id", invocationId)
                              .add("arguments", arguments)
                              .build();
    makeRequest(GQL.UPDATE_SCHEDULING_SPEC_GOALS_ARGUMENTS, variables);
  }

  public void updateSchedulingSpecEnabled(int invocationId, boolean enabled) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("goal_invocation_id", invocationId)
                              .add("enabled", enabled)
                              .build();
    makeRequest(GQL.UPDATE_SCHEDULING_SPEC_GOALS_ENABLED, variables);
  }

  public void updateSchedulingSpecVersion(int invocationId, int version) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("goal_invocation_id", invocationId)
                              .add("goal_revision", version)
                              .build();
    makeRequest(GQL.UPDATE_SCHEDULING_SPEC_GOALS_VERSION, variables);
  }

  public SchedulingDSLTypesResponse getSchedulingDslTypeScript(int missionModelId) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("missionModelId", missionModelId)
                              .build();
    return SchedulingDSLTypesResponse.fromJSON(makeRequest(GQL.GET_SCHEDULING_DSL_TYPESCRIPT, variables)
                                                   .getJsonObject("schedulingDslTypescript"));
  }

  public SchedulingDSLTypesResponse getSchedulingDslTypeScript(int missionModelId, int planId) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("missionModelId", missionModelId)
                              .add("planId", planId)
                              .build();
    return SchedulingDSLTypesResponse.fromJSON(makeRequest(GQL.GET_SCHEDULING_DSL_TYPESCRIPT, variables)
                                                   .getJsonObject("schedulingDslTypescript"));
  }
  //endregion

  //region Simulation Datasets
  public SimulationDataset getSimulationDataset(int simDatasetId) throws IOException {
    final var data = makeRequest(GQL.GET_SIMULATION_DATASET, Json.createObjectBuilder().add("id", simDatasetId).build())
            .getJsonObject("simulationDataset");
    return SimulationDataset.fromJSON(data);
  }
  public SimulationDataset getSimulationDatasetByDatasetId(int datasetId) throws IOException {
    final var data = makeRequest(
            GQL.GET_SIMULATION_DATASET_BY_DATASET_ID,
            Json.createObjectBuilder().add("id", datasetId).build())
            .getJsonArray("simulation_dataset");
    assert(data.size() == 1);
    return SimulationDataset.fromJSON(data.getJsonObject(0));
  }
  public Map<String, List<ProfileSegment>> getProfiles(int datasetId) throws IOException {
    final var variables = Json.createObjectBuilder().add("datasetId", datasetId).build();
    final var profiles = makeRequest(GQL.GET_PROFILES, variables).getJsonArray("profile");

    // Process Profile Map
    final var map = new HashMap<String, List<ProfileSegment>>();
    for(final var entry : profiles) {
      final JsonObject e = entry.asJsonObject();
      final String name = e.getString("name");
      map.put(name, e.getJsonArray("profile_segments").getValuesAs(ProfileSegment::fromJSON));
    }
    return map;
  }

  public Map<String, Topic> getTopicsEvents(int datasetId) throws IOException {
    final var variables = Json.createObjectBuilder().add("datasetId", datasetId).build();
    final var topics = makeRequest(GQL.GET_TOPIC_EVENTS, variables).getJsonArray("topic");
    final var topicList = topics.getValuesAs(Topic::fromJSON);
    // Collect into map for ease of use
    return topicList.stream().collect(Collectors.toMap(Topic::name, Function.identity()));
  }

  public int insertSimDataset(
      int simId,
      String simStartTime,
      String simEndTime,
      String status,
      JsonObject simArguments,
      int planRevision
  ) throws IOException {
    final var insertSimDatasetBuilder = Json.createObjectBuilder()
                                          .add("simulation_id", simId)
                                          .add("simulation_start_time", simStartTime)
                                          .add("simulation_end_time", simEndTime)
                                          .add("status", status)
                                          .add("arguments", simArguments)
                                          .add("plan_revision", planRevision);
    final var variables = Json.createObjectBuilder().add("simulationDataset", insertSimDatasetBuilder).build();
    // Only the Hasura Admin role may insert into this table
    return makeRequest(GQL.INSERT_SIMULATION_DATASET, variables, hasuraAdminHeader)
        .getJsonObject("simulation_dataset")
        .getInt("dataset_id");
  }

  public void insertProfile(
      int datasetId,
      String name,
      String duration,
      JsonObject type,
      List<ProfileSegment> segments
  ) throws IOException
  {
    // Insert Profile
    final var profileVariables = Json.createObjectBuilder()
                                     .add("datasetId", datasetId)
                                     .add("duration", duration)
                                     .add("name", name)
                                     .add("type", type)
                                     .build();
    final int profileId = makeRequest(GQL.INSERT_PROFILE, profileVariables, hasuraAdminHeader)
        .getJsonObject("insert_profile_one")
        .getInt("id");

    // Insert Profile Segments
    final var segmentsBuilder = Json.createArrayBuilder();
    segments.forEach(s -> segmentsBuilder.add(s.toJSON(datasetId, profileId)));
    final var segmentVariables = Json.createObjectBuilder()
                                     .add("segments", segmentsBuilder)
                                     .build();
    makeRequest(GQL.INSERT_PROFILE_SEGMENTS, segmentVariables, hasuraAdminHeader);
  }
  //endregion

  //region Sequencing
  public static final Path COMMAND_DICTIONARY_PATH = Path.of("..",  "sequencing-server", "cdict", "command_banananation.xml");
  public static final Path PARAMETER_DICTIONARY_PATH = Path.of("..", "sequencing-server", "cdict", "parameter_banananation.xml");
  public static final Path CHANNEL_DICTIONARY_PATH = Path.of("..", "sequencing-server", "cdict", "channel_banananation.xml");

  /**
   * Read a sequencing dictionary file and replace all references to the strings
   * "1.0.0.0", "1.0.0.1", and "Banana Nation" with a UUID
   * @param dictionary the Path to the dictionary to be read
   * @return the contents of the dictionary file with replacements made.
   */
  private String readDictionary(Path dictionary) throws IOException {
    final var fileContents = String.join("\n", Files.readAllLines(dictionary, StandardCharsets.UTF_8));

    // Generate a UUID for the dictionary's name and version to avoid conflicts when testing.
    final var UUID = java.util.UUID.randomUUID().toString();
    return fileContents.replaceAll("(1\\.0\\.0\\.0)|(1\\.0\\.0\\.1)|(Banana Nation)", UUID);
  }

  public int putCommandDictionary() throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("dictionary", readDictionary(COMMAND_DICTIONARY_PATH))
                              .build();
    final var results = makeRequest(GQL.CREATE_REAL_DICTIONARY, variables);
    return results.getJsonObject("dict").getJsonObject("command").getInt("id");
  }
  public int putChannelDictionary() throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("dictionary", readDictionary(CHANNEL_DICTIONARY_PATH))
                              .build();
    final var results = makeRequest(GQL.CREATE_REAL_DICTIONARY, variables);
    return results.getJsonObject("dict").getJsonObject("channel").getInt("id");
  }
  public int putParameterDictionary() throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("dictionary", readDictionary(PARAMETER_DICTIONARY_PATH))
                              .build();
    final var results = makeRequest(GQL.CREATE_REAL_DICTIONARY, variables);
    return results.getJsonObject("dict").getJsonObject("parameter").getInt("id");
  }

  /**
   * Delete a command dictionary.
   */
  public void deleteCommandDictionary(int dictId) throws IOException {
    makeRequest(GQL.DELETE_COMMAND_DICTIONARY, Json.createObjectBuilder().add("id", dictId).build());
  }
  public void deleteChannelDictionary(int dictId) throws IOException {
    makeRequest(GQL.DELETE_CHANNEL_DICTIONARY, Json.createObjectBuilder().add("id", dictId).build());
  }
  public void deleteParameterDictionary(int dictId) throws IOException {
    makeRequest(GQL.DELETE_PARAMETER_DICTIONARY, Json.createObjectBuilder().add("id", dictId).build());
  }

  /**
   * Create a parcel with a command dictionary, a parameter dictionary, and a channel dictionary.
   * @return the parcel's database id
   */
  public int createParcel(String parcelName, int commandDictionaryId, int parameterDictionaryId, int channelDictionaryId) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("commandDictionaryID", commandDictionaryId)
                              .add("channelDictionaryID", channelDictionaryId)
                              .add("parameterDictionaryID", parameterDictionaryId)
                              .add("name", parcelName)
                              .build();
    final var results = makeRequest(GQL.CREATE_PARCEL, variables);
    return results.getJsonObject("insert_parcel").getInt("id");
  }

  /**
   * Creates a parcel with only a command dictionary.
   * @return the parcel's database id
   */
  public int createParcel(String parcelName, int commandDictionaryId) throws IOException {
    final var insertParcelBuilder = Json.createObjectBuilder()
                                            .add("name", parcelName)
                                            .add("command_dictionary_id", commandDictionaryId);

    final var variables = Json.createObjectBuilder().add("parcel", insertParcelBuilder).build();

    return makeRequest(GQL.CREATE_PARCEL, variables)
        .getJsonObject("parcel")
        .getInt("id");
  }

  public void deleteParcel(int parcelId) throws IOException {
    makeRequest(GQL.DELETE_PARCEL, Json.createObjectBuilder().add("id", parcelId).build());
  }

  /**
   * Create a sequence template for an activity type using a stock SeqN definition of "C ECHO 'activityType'".
   */
  public int insertSequenceTemplate(final int parcelId, final int missionModelId, final String activityType)
  throws IOException
  {
    return insertSequenceTemplate(
        "%s.tpl".formatted(activityType),
        parcelId,
        missionModelId,
        activityType,
        "SeqN",
        "C ECHO \"%s\"".formatted(activityType)
    );
  }

  /**
   * Create a sequence template for an activity type.
   * @param name the name of the template
   * @param parcelId the parcel the template uses
   * @param missionModelId the model the template is associated
   * @param activityType the activity type the template is for
   * @param language the sequencing language the template is in
   * @param templateDefinition the template's definition
   * @return the template's id
   */
  public int insertSequenceTemplate(
      final String name,
      final int parcelId,
      final int missionModelId,
      final String activityType,
      final String language,
      final String templateDefinition
  ) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("name", name)
                              .add("parcelId", parcelId)
                              .add("modelId", missionModelId)
                              .add("activityTypeName", activityType)
                              .add("language", language)
                              .add("templateDefinition", templateDefinition)
                              .build();
    return makeRequest(GQL.CREATE_SEQUENCE_TEMPLATE, variables).getJsonObject("template").getInt("id");
  }

  public void deleteSequenceTemplate(final int templateId) throws IOException {
    makeRequest(GQL.DELETE_SEQUENCE_TEMPLATE, Json.createObjectBuilder().add("templateId", templateId).build());
  }

  /**
   * Create a sequence for a simulation dataset.
   */
  public void insertSequence(final String seqId, final int simDatasetId) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("seq_id", seqId)
                              .add("simulation_dataset_id", simDatasetId)
                              .build();
    makeRequest(GQL.CREATE_SEQUENCE, variables);
  }

  public void deleteSequence(final String seqId, final int simDatasetId) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("seqId", seqId)
                              .add("simDatasetId", simDatasetId)
                              .build();
    makeRequest(GQL.DELETE_SEQUENCE, variables);
  }

  /**
   * Insert a sequence filter that uses only static types
   */
  public int insertSequenceFilter(int modelId, String ...activityTypes) throws IOException {
    final var filterArrayBuilder = Json.createArrayBuilder();
    for(final var type : activityTypes) {
      filterArrayBuilder.add(type);
    }
    final var filterBuilder = Json.createObjectBuilder().add("static_types", filterArrayBuilder);
    final var variables = Json.createObjectBuilder()
                              .add("definition", Json.createObjectBuilder()
                                                     .add("model_id", modelId)
                                                     .add("filter", filterBuilder)
                                                     .add("name", "Test Filter for Model "+modelId));
    return makeRequest(GQL.INSERT_SEQUENCE_FILTER, variables.build())
      .getJsonObject("sequenceFilter")
      .getInt("id");
  }

  /**
   * Filter a simulation dataset using the specified sequence filter and apply the results to the specified sequence.
   * @param simDataset the sim dataset to filter
   * @param seqFilterId the id of the filter to be applied
   * @param seqId the id of the sequence the results will be applied to
   */
  public void applySequenceFilter(SimulationDataset simDataset, int seqFilterId, String seqId) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("simulationDatasetId", simDataset.id())
                              .add("seqId", seqId)
                              .add("filterId", seqFilterId)
                              // Hasura cannot handle timestamps specified using +00:00 syntax, so it needs to be converted to "Z"
                              .add("timeRangeStart", simDataset.simStartTime().split("\\+")[0]+"Z")
                              .add("timeRangeEnd", simDataset.simEndTime().split("\\+")[0]+"Z");
    makeRequest(GQL.APPLY_SEQUENCE_FILTER, variables.build());
  }

  /**
   * Run sequence expansion and expect it to fail.
   * @return The HasuraRequestFailure from this expansion failing.
   */
  public HasuraRequestFailure expandFailingSequenceTemplates(
      final int simulationDatasetId,
      final Boolean force,
      String ...seqIds
  ) {
    return assertThrowsExactly(HasuraRequestFailure.class, () -> expandSequenceTemplates(simulationDatasetId, force, seqIds));
  }

  /**
   * Run sequence expansion and return the request details.
   */
  public TemplateExpansionRequest expandSequenceTemplates(
      final int simulationDatasetId,
      final Boolean force,
      String ...seqIds
  ) throws IOException
  {
    final var seqIdArray = Json.createArrayBuilder();
    for(final var seqId : seqIds) {
      seqIdArray.add(seqId);
    }
    final var variables = Json.createObjectBuilder()
                              .add("simulationDatasetId", simulationDatasetId)
                              .add("seqIds", seqIdArray);

    if(force != null) {
      variables.add("force", force);
    }

    final var reqId = makeRequest(GQL.EXPAND_ALL_SEQ_TEMPLATES, variables.build())
        .getJsonObject("expandAllTemplates")
        .getInt("id");
    return getTemplateExpansionRequest(reqId);
  }

  /**
   * Lookup a template expansion request by id
   */
  public TemplateExpansionRequest getTemplateExpansionRequest(int requestId) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("requestId", requestId)
                              .build();
    final var request = makeRequest(GQL.GET_TEMPLATE_EXPANSION_REQUEST, variables).getJsonObject("request");
    return TemplateExpansionRequest.fromJSON(request);
  }

  /**
   * Get an expanded template using its simulation dataset id and sequence id.
   */
  public ExpandedTemplate getExpandedTemplate(int simDatasetId, String seqId) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("simDatasetId", simDatasetId)
                              .add("seqId", seqId)
                              .build();
    final var templates = makeRequest(GQL.GET_EXPANDED_TEMPLATES, variables)
        .getJsonArray("templates")
        .getValuesAs(ExpandedTemplate::fromJSON);

    // There should be exactly one template for this, unless the same sequence has been expanded twice
    assertEquals(1, templates.size());
    return templates.getFirst();
  }
  //endregion

  //region External Datasets
  public int insertExternalDataset(
      int planId,
      String datasetStartTimestamp,
      List<ExternalDataset.ProfileInput> profileSet
  ) throws IOException {
    final var profileSetBuilder = Json.createObjectBuilder();
    profileSet.forEach(e -> profileSetBuilder.add(e.name(), e.toJSON()));
    final var variables = Json.createObjectBuilder()
                              .add("plan_id", planId)
                              .add("simulation_dataset_id", JsonValue.NULL)
                              .add("dataset_start", datasetStartTimestamp)
                              .add("profile_set",profileSetBuilder)
                              .build();
    return makeRequest(GQL.ADD_EXTERNAL_DATASET, variables)
        .getJsonObject("addExternalDataset")
        .getInt("datasetId");
  }

  public int insertExternalDataset(
      int planId,
      int simulationDatasetId,
      String datasetStartTimestamp,
      List<ExternalDataset.ProfileInput> profileSet) throws IOException {
        final var profileSetBuilder = Json.createObjectBuilder();
    profileSet.forEach(e -> profileSetBuilder.add(e.name(), e.toJSON()));
    final var variables = Json.createObjectBuilder()
                              .add("plan_id", planId)
                              .add("simulation_dataset_id", simulationDatasetId)
                              .add("dataset_start", datasetStartTimestamp)
                              .add("profile_set",profileSetBuilder)
                              .build();
    return makeRequest(GQL.ADD_EXTERNAL_DATASET, variables)
        .getJsonObject("addExternalDataset")
        .getInt("datasetId");
  }

  public void extendExternalDataset(int datasetId, List<ExternalDataset.ProfileInput> profileSet) throws IOException {
    final var profileSetBuilder = Json.createObjectBuilder();
    profileSet.forEach(e -> profileSetBuilder.add(e.name(), e.toJSON()));
    final var variables = Json.createObjectBuilder()
                              .add("dataset_id", datasetId)
                              .add("profile_set", profileSetBuilder)
                              .build();
    makeRequest(GQL.EXTEND_EXTERNAL_DATASET, variables);
  }

  public ExternalDataset getExternalDataset(int planId, int datasetId) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("plan_id", planId)
                              .add("dataset_id", datasetId)
                              .build();
    final var dataset = makeRequest(GQL.GET_EXTERNAL_DATASET, variables).getJsonObject("externalDataset");
    return ExternalDataset.fromJSON(dataset);
  }

  public void deleteExternalDataset(int planId, int datasetId) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("plan_id", planId)
                              .add("dataset_id", datasetId)
                              .build();
    makeRequest(GQL.DELETE_EXTERNAL_DATASET, variables);
  }
  //endregion

  // region External Events
  public String insertExternalSourceType(
      String name,
      String attributeSchema
  ) throws IOException {
    final var insertExternalSourceTypeBuilder = Json.createObjectBuilder()
                              .add("name", name)
                              .add("attribute_schema", attributeSchema)
                              .build();
    final var variables = Json.createObjectBuilder().add("sourceType", insertExternalSourceTypeBuilder).build();
    return makeRequest(GQL.CREATE_EXTERNAL_SOURCE_TYPE, variables)
        .getJsonObject("createExternalSourceType")
        .getString("name");
  }
  public String insertExternalEventType(
      String name,
      String attributeSchema
  ) throws IOException {
    final var insertExternalSourceTypeBuilder = Json.createObjectBuilder()
                                                    .add("name", name)
                                                    .add("attribute_schema", attributeSchema)
                                                    .build();
    final var variables = Json.createObjectBuilder().add("eventType", insertExternalSourceTypeBuilder).build();
    return makeRequest(GQL.CREATE_EXTERNAL_EVENT_TYPE, variables)
        .getJsonObject("createExternalEventType")
        .getString("name");
  }
  public String insertDerivationGroup(
      String name,
      String sourceTypeName
  ) throws IOException {
    final var insertDerivationGroupBuilder = Json.createObjectBuilder()
                                                    .add("name", name)
                                                    .add("source_type_name", sourceTypeName)
                                                    .build();
    final var variables = Json.createObjectBuilder().add("derivationGroup", insertDerivationGroupBuilder).build();
    return makeRequest(GQL.CREATE_DERIVATION_GROUP, variables)
        .getJsonObject("createDerivationGroup")
        .getString("name");
  }
  public String insertExternalSource(
    ExternalSource externalSource
  ) throws IOException {
    final var insertExternalSourceBuilder = Json.createObjectBuilder()
        .add("key", externalSource.key())
        .add("source_type_name", externalSource.source_type_name())
        .add("derivation_group_name", externalSource.derivation_group_name())
        .add("valid_at", externalSource.valid_at())
        .add("start_time", externalSource.start_time())
        .add("end_time", externalSource.end_time())
        .add("created_at", externalSource.created_at())
        .add("attributes", externalSource.attributes())
        .build();
    final var variables = Json.createObjectBuilder().add("object", insertExternalSourceBuilder).build();
    return makeRequest(GQL.CREATE_EXTERNAL_SOURCE, variables)
        .getJsonObject("insertExternalSource")
        .getString("key");
  }
  public JsonArray insertExternalEvents(
    List<ExternalEvent> externalEvents
  ) throws IOException {
    JsonArrayBuilder formattedEvents = Json.createArrayBuilder();
    for (ExternalEvent e : externalEvents) {
      formattedEvents.add(
          Json.createObjectBuilder()
              .add("key", e.key())
              .add("event_type_name", e.event_type_name())
              .add("source_key", e.source_key())
              .add("derivation_group_name", e.derivation_group_name())
              .add("start_time", e.start_time())
              .add("duration", e.duration())
              .add("attributes", e.attributes())
              .build()
      );
    }
    final var variables = Json.createObjectBuilder()
                              .add("objects", formattedEvents.build())
                              .build();
    return makeRequest(GQL.CREATE_EXTERNAL_EVENTS, variables)
        .getJsonObject("insertExternalEvents")
        .getJsonArray("returning");
  }
  public String insertPlanDerivationGroupAssociation(
      int planId,
      String derivationGroupName
  ) throws IOException {
    final var insertPlanDerivationGroupBuilder = Json.createObjectBuilder()
                                                 .add("plan_id", planId)
                                                 .add("derivation_group_name", derivationGroupName)
                                                 .build();
    final var variables = Json.createObjectBuilder().add("source", insertPlanDerivationGroupBuilder).build();
    return makeRequest(GQL.CREATE_PLAN_DERIVATION_GROUP, variables)
        .getJsonObject("planExternalSourceLink")
        .getString("derivation_group_name");
  }

  public String deleteExternalSourceType(
    String name
  ) throws IOException {
    final var variables = Json.createObjectBuilder()
                                  .add("name", name)
                                  .build();
    return makeRequest(GQL.DELETE_EXTERNAL_SOURCE_TYPE, variables)
        .getJsonObject("deleteExternalSourceType")
        .getString("name");
  }
  public String deleteExternalEventType(
      String name
  ) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("name", name)
                              .build();
    return makeRequest(GQL.DELETE_EXTERNAL_EVENT_TYPE, variables)
        .getJsonObject("deleteExternalEventType")
        .getString("name");
  }
  public JsonArray deleteDerivationGroup(
      String name
  ) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("name", name)
                              .build();
    return makeRequest(GQL.DELETE_DERIVATION_GROUP, variables)
        .getJsonObject("deleteDerivationGroup")
        .getJsonArray("returning");
  }

  public String deleteExternalSource(
      String sourceKey,
      String derivationGroupName
  ) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("sourceKey", sourceKey)
                              .add("derivationGroupName", derivationGroupName)
                              .build();
    // NOTE: this deletes external events as well, as deletions of sources cascade to their contained events.
    var result = makeRequest(GQL.DELETE_EXTERNAL_SOURCE, variables);

    // some test runs won't successfully add a source, so the result is just null.
    if (!result.containsKey("deleteExteralSource")) {
      return "No source found.";
    }
    return result
        .getJsonObject("deleteExternalSource")
        .getString("key");
  }

  public JsonArray deleteEventsBySource(
      String sourceKey,
      String derivationGroupName
  ) throws IOException
  {
    final var variables = Json.createObjectBuilder()
                              .add("externalSourceKey", sourceKey)
                              .add("derivationGroupName", derivationGroupName)
                              .build();
    // NOTE: this deletes external events as well, as deletions of sources cascade to their contained events.
    return makeRequest(GQL.DELETE_EXTERNAL_EVENTS_BY_SOURCE, variables)
        .getJsonObject("deleteExternalEventsBySource")
        .getJsonArray("returning");
  }

  public String deleteExternalSource(
      ExternalSource externalSource
  ) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("sourceKey", externalSource.key())
                              .add("derivationGroupName", externalSource.derivation_group_name())
                              .build();
    // NOTE: this deletes external events as well, as deletions of sources cascade to their contained events.
    return makeRequest(GQL.DELETE_EXTERNAL_SOURCE, variables)
        .getJsonObject("deleteExternalSource")
        .getString("key");
  }
  public String deletePlanDerivationGroupAssociation(
      int planId,
      String derivationGroupName
  ) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("planId", planId)
                              .add("derivationGroupName", derivationGroupName)
                              .build();
    return makeRequest(GQL.DELETE_PLAN_DERIVATION_GROUP, variables)
        .getJsonObject("planDerivationGroupLink")
        .getString("derivation_group_name");
  }
  // endregion

  //region Constraints
  /**
   * Check Constraints and only return the set of constraint results
   */
  public List<ConstraintActionResponse.ConstraintRecord> checkConstraintsJustResults(int planID) throws IOException {
    return checkConstraints(planID).constraintsRun();
  }

  /**
   * Check Constraints and only return the set of constraint results
   */
  public List<ConstraintActionResponse.ConstraintRecord> checkConstraintsJustResults(int planID, int simulationDatasetID) throws IOException {
    return checkConstraints(planID, simulationDatasetID).constraintsRun();
  }

  public ConstraintActionResponse checkConstraints(int planID) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("planId", planID)
                              .add("simulationDatasetId", JsonValue.NULL)
                              .build();
    final var constraintResults = makeRequest(GQL.CHECK_CONSTRAINTS, variables).getJsonObject("constraintViolations");
    return ConstraintActionResponse.fromJson(constraintResults);
  }

  public ConstraintActionResponse checkConstraints(int planID, int simulationDatasetID) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("planId", planID)
                              .add("simulationDatasetId", simulationDatasetID)
                              .build();
    final var constraintResults = makeRequest(GQL.CHECK_CONSTRAINTS, variables).getJsonObject("constraintViolations");
    return ConstraintActionResponse.fromJson(constraintResults);
  }

  public ConstraintRequest getConstraintRequest(int requestId) throws IOException {
    final var variables = Json.createObjectBuilder().add("request_id", requestId).build();
    final var constraintRequest = makeRequest(GQL.GET_CONSTRAINT_REQUEST, variables).getJsonObject("constraint_request");
    return ConstraintRequest.fromJSON(constraintRequest);
  }

  /**
   * Insert a new procedural constraint, not attached to any plan or model.
   * @return the constraint id
   */
  public int insertProceduralConstraint(String name, String description, int jarId) throws IOException {
    final var constraintMetadataBuilder = Json.createObjectBuilder()
                                              .add("name", name)
                                              .add("description", description);

    final var constraintDefinitionBuilder = Json.createObjectBuilder()
                                                .add("type", "JAR")
                                                .add("uploaded_jar_id", jarId)
                                                .add("metadata", Json.createObjectBuilder()
                                                                     .add("data", constraintMetadataBuilder));
    final var variables = Json.createObjectBuilder()
                              .add("constraint", constraintDefinitionBuilder)
                              .build();
    return makeRequest(GQL.INSERT_CONSTRAINT, variables)
        .getJsonObject("constraint")
        .getInt("constraint_id");
  }

  /**
   * Insert a new EDSL constraint, not attached to any plan or model.
   * @return the constraint id
   */
  public int insertEDSLConstraint(String name, String description, String definition) throws IOException {
    final var constraintMetadataBuilder = Json.createObjectBuilder()
                                              .add("name", name)
                                              .add("description", description);

    final var constraintDefinitionBuilder = Json.createObjectBuilder()
                                                .add("type", "EDSL")
                                                .add("definition", definition)
                                                .add("metadata", Json.createObjectBuilder()
                                                                     .add("data", constraintMetadataBuilder));
    final var variables = Json.createObjectBuilder()
                              .add("constraint", constraintDefinitionBuilder)
                              .build();
    return makeRequest(GQL.INSERT_CONSTRAINT, variables)
        .getJsonObject("constraint")
        .getInt("constraint_id");
  }

  public ConstraintInvocationId insertModelConstraint(String name, int modelId, String definition, String description) throws IOException {
    final var constraintInsertBuilder = Json.createObjectBuilder()
                                            .add("model_id", modelId)
                                            .add("constraint_metadata",
                                                 Json.createObjectBuilder()
                                                     .add("data",
                                                          Json.createObjectBuilder()
                                                              .add("name", name)
                                                              .add("description", description)
                                                              .add("versions",
                                                                   Json.createObjectBuilder()
                                                                       .add("data",
                                                                            Json.createObjectBuilder()
                                                                                .add("definition", definition)))));
    final var variables = Json.createObjectBuilder().add("constraint", constraintInsertBuilder).build();
    final var resp = makeRequest(GQL.INSERT_MODEL_SPEC_CONSTRAINT, variables).getJsonObject("constraint");
    return new ConstraintInvocationId(
        resp.getInt("constraint_id"),
        resp.getInt("invocation_id")
    );
  }

  public ConstraintInvocationId insertPlanConstraint(String name, int planId, String definition, String description) throws IOException {
    final var constraintInsertBuilder = Json.createObjectBuilder()
                                            .add("plan_id", planId)
                                            .add("constraint_metadata",
                                                 Json.createObjectBuilder()
                                                     .add("data",
                                                          Json.createObjectBuilder()
                                                              .add("name", name)
                                                              .add("description", description)
                                                              .add("versions",
                                                                   Json.createObjectBuilder()
                                                                       .add("data",
                                                                            Json.createObjectBuilder()
                                                                                .add("definition", definition)))));
    final var variables = Json.createObjectBuilder().add("constraint", constraintInsertBuilder).build();
    final var resp = makeRequest(GQL.INSERT_PLAN_SPEC_CONSTRAINT, variables).getJsonObject("constraint");
    return new ConstraintInvocationId(
      resp.getInt("constraint_id"),
      resp.getInt("invocation_id")
    );
  }

  /**
   * Add an invocation of an existing constraint to a plan.
   * @return the generated invocation id
   */
  public ConstraintInvocationId insertPlanConstraint(int planId, int constraintId) throws IOException {
    final var constraintInsertBuilder = Json.createObjectBuilder()
                                            .add("plan_id", planId)
                                            .add("constraint_id", constraintId);
    final var variables = Json.createObjectBuilder().add("constraint", constraintInsertBuilder).build();
    final var resp = makeRequest(GQL.INSERT_PLAN_SPEC_CONSTRAINT, variables).getJsonObject("constraint");
    return new ConstraintInvocationId(
        resp.getInt("constraint_id"),
        resp.getInt("invocation_id")
    );
  }

  public void updateConstraintArguments(ConstraintInvocationId constraintId, JsonObject arguments) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("invocation_id", constraintId.invocationId())
                              .add("arguments", arguments)
                              .build();
    makeRequest(GQL.UPDATE_CONSTRAINT_ARGUMENTS, variables);
  }

  public void updatePlanConstraintSpecVersion(ConstraintInvocationId invocationId, int constraintRevision) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("invocation_id", invocationId.invocationId())
                              .add("constraint_revision", constraintRevision)
                              .build();
    makeRequest(GQL.UPDATE_CONSTRAINT_SPEC_VERSION, variables);
  }

  public void updatePlanConstraintSpecEnabled(ConstraintInvocationId invocationId, boolean enabled) throws IOException {
    final var variables = Json.createObjectBuilder()
                              .add("invocation_id", invocationId.invocationId())
                              .add("enabled", enabled)
                              .build();
    makeRequest(GQL.UPDATE_CONSTRAINT_SPEC_ENABLED, variables);
  }

  public int updateConstraintDefinition(int constraintId, String definition) throws IOException{
    final var variables = Json.createObjectBuilder()
                              .add("constraintId", constraintId)
                              .add("constraintDefinition", definition)
                              .build();
    return makeRequest(GQL.UPDATE_CONSTRAINT, variables).getJsonObject("constraint").getInt("revision");
  }

  /**
   * Remove an invocation of a constraint from a plan's specification
   */
  public void deleteConstraintInvocationPlanSpec(ConstraintInvocationId invocationId) throws IOException {
    final var variables = Json.createObjectBuilder().add("invocationId", invocationId.invocationId()).build();
    makeRequest(GQL.DELETE_CONSTRAINT_FROM_PLAN_SPEC, variables);
  }

  /**
   * Delete a constraint
   */
  public void deleteConstraint(int constraintId) throws IOException {
    final var variables = Json.createObjectBuilder().add("id", constraintId).build();
    makeRequest(GQL.DELETE_CONSTRAINT, variables);
  }
  //endregion

  //region User and Roles
  public void createUser(User user) throws IOException {
    final var userInsertBuilder = Json.createObjectBuilder()
                                      .add("username", user.name())
                                      .add("default_role", user.defaultRole());
    final var allowedRolesBuilder = Json.createObjectBuilder();
    for(final var role : user.allowedRoles()) {
      allowedRolesBuilder.add("username", user.name());
      allowedRolesBuilder.add("allowed_role", role);
    }

    final var variables = Json.createObjectBuilder()
                              .add("user", userInsertBuilder)
                              .add("allowed_roles", allowedRolesBuilder)
                              .build();
    makeRequest(GQL.CREATE_USER, variables);
  }

  public void deleteUser(User user) throws IOException {
    final var variables = Json.createObjectBuilder().add("username", user.name()).build();
    makeRequest(GQL.DELETE_USER, variables);
  }

  public void addPlanCollaborator(User collaborator, int planId) throws IOException {
    final var planCollabBuilder = Json.createObjectBuilder()
                                      .add("plan_id", planId)
                                      .add("collaborator", collaborator.name());
    final var variables = Json.createObjectBuilder().add("collaborator", planCollabBuilder).build();
    makeRequest(GQL.ADD_PLAN_COLLABORATOR, variables);
  }

  public ActionPermissionsSet getActionPermissionsForRole(String role) throws IOException {
    final var variables = Json.createObjectBuilder().add("role", role).build();
    final var permissions = makeRequest(GQL.GET_ROLE_ACTION_PERMISSIONS, variables).getJsonObject("permissions");
    return ActionPermissionsSet.fromJSON(permissions.getJsonObject("action_permissions"));
  }

  public void updateActionPermissionsForRole(String role, ActionPermissionsSet permissions) throws IOException{
    final var variables = Json.createObjectBuilder()
                              .add("role", role)
                              .add("action_permissions", permissions.toJSON())
                              .build();
    makeRequest(GQL.UPDATE_ROLE_ACTION_PERMISSIONS, variables);
  }
  //endregion

  //region Workspaces
  /**
   * Creates a mocked command dictionary for the sake of creating Workspaces.
   * Use createCommandDictionary if a real dictionary is required for tests.
   * @return the dictionary's database id
   */
  public int createMockCommandDictionary(String mission, String version) throws IOException {
    final var insertCommandDictionaryBuilder = Json.createObjectBuilder()
                                          .add("dictionary_path", "mock_path")
                                          .add("mission", mission)
                                          .add("version", version);

    final var variables = Json.createObjectBuilder().add("cdict", insertCommandDictionaryBuilder).build();
    // Only the Hasura Admin role may insert into this table
    return makeRequest(GQL.CREATE_MOCK_COMMAND_DICTIONARY, variables, hasuraAdminHeader)
        .getJsonObject("dictionary")
        .getInt("id");
  }

  /**
   * Change the workspace's owner to another user
   */
  public void changeWorkspaceOwner(int workspaceId, User newOwner) throws IOException {
    makeRequest(GQL.CHANGE_WS_OWNER, Json.createObjectBuilder()
                                         .add("id", workspaceId)
                                         .add("newOwner", newOwner.name())
                                         .build());
  }

  /**
   * Add a workspace collaborator
   */
  public void addWorkspaceCollaborator(User collaborator, int workspaceId) throws IOException {
    final var wsCollabBuilder = Json.createObjectBuilder()
                                    .add("workspace_id", workspaceId)
                                    .add("collaborator", collaborator.name());
    final var variables = Json.createObjectBuilder().add("collaborator", wsCollabBuilder).build();
    makeRequest(GQL.ADD_WORKSPACE_COLLABORATOR, variables);
  }
  //endregion
}


