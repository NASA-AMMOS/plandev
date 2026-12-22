package gov.nasa.ammos.plandev.e2e.utils;

public enum GQL {
  ADD_EXTERNAL_DATASET("""
    mutation addExternalDataset($plan_id: Int!, $simulation_dataset_id: Int, $dataset_start: String!, $profile_set: ProfileSet!) {
      addExternalDataset(
        planId: $plan_id
        simulationDatasetId: $simulation_dataset_id
        datasetStart: $dataset_start
        profileSet: $profile_set
      ) {
        datasetId
      }
    }"""),
  ADD_PLAN_COLLABORATOR("""
    mutation addPlanCollaborator($collaborator: plan_collaborators_insert_input!) {
      insert_plan_collaborators_one(object: $collaborator) {
        collaborator
        plan_id
      }
    }"""),
  ADD_WORKSPACE_COLLABORATOR("""
    mutation addWorkspaceCollaborator($collaborator: workspace_collaborators_insert_input!) {
      insert_workspace_collaborators_one(object: $collaborator) {
        collaborator
        workspace_id
      }
    }"""),
  ASSIGN_ACTIVITY_TO_SEQUENCE("""
    mutation InsertSequenceToActivity($input: sequence_to_simulated_activity_insert_input!) {
      sequence: insert_sequence_to_simulated_activity_one(
        object: $input,
        on_conflict: {
          constraint: sequence_to_simulated_activity_primary_key,
          update_columns: [seq_id]
        }
      ) {
        seq_id
      }
    }"""),
  APPLY_SEQUENCE_FILTER("""
    mutation ApplyActivitiesByFilter($filterId: Int!, $simulationDatasetId: Int!, $seqId: String!, $timeRangeEnd: String!, $timeRangeStart: String!) {
      result: assignActivitiesByFilter(
        filterId: $filterId,
        simulationDatasetId: $simulationDatasetId,
        seqId: $seqId,
        timeRangeEnd: $timeRangeEnd,
        timeRangeStart: $timeRangeStart
      ) {
        success
      }
    }"""),
  ASSIGN_TEMPLATE_TO_SIMULATION("""
    mutation AssignTemplateToSimulation($simulation_id: Int!, $simulation_template_id: Int!) {
      update_simulation_by_pk(pk_columns: {id: $simulation_id}, _set: {simulation_template_id: $simulation_template_id}) {
        simulation_template_id
      }
    }"""),
  CANCEL_SCHEDULING("""
    mutation cancelScheduling($analysis_id: Int!) {
      update_scheduling_request_by_pk(pk_columns: {analysis_id: $analysis_id}, _set: {canceled: true}) {
        analysis_id
        specification_id
        specification_revision
        canceled
        reason
        status
      }
    }"""),
  CANCEL_SIMULATION("""
    mutation cancelSimulation($id: Int!) {
      update_simulation_dataset_by_pk(pk_columns: {id: $id}, _set: {canceled: true}) {
        simulationDatasetId: id
        canceled
        reason
        status
      }
    }"""),
  CHANGE_WS_OWNER("""
    mutation changeWsOwner($id:Int!, $newOwner: String! ) {
      update_workspace_by_pk(pk_columns: {id:$id}, _set: {owner: $newOwner}) {
        owner
      }
    }"""),
  CHECK_CONSTRAINTS("""
    query checkConstraints($planId: Int!, $simulationDatasetId: Int) {
      constraintViolations(planId: $planId, simulationDatasetId: $simulationDatasetId) {
        requestId
        constraintsRun {
          success
          constraintInvocationId
          constraintId
          constraintRevision
          constraintName
          results {
            resourceIds
            gaps {
              end
              start
            }
            violations {
              message
              activityInstanceIds
              windows {
                end
                start
              }
            }
          }
          errors {
            message
            stack
            location {
              column
              line
            }
          }
        }
      }
    }"""),
  CREATE_ACTIVITY_DIRECTIVE("""
    mutation CreateActivityDirective($activityDirectiveInsertInput: activity_directive_insert_input!) {
      createActivityDirective: insert_activity_directive_one(object: $activityDirectiveInsertInput) {
        id
      }
    }"""),
  CREATE_EXTERNAL_EVENT_TYPE("""
    mutation CreateExternalEventType($eventType: external_event_type_insert_input!) {
      createExternalEventType: insert_external_event_type_one(object: $eventType) {
        name
      }
    }"""),
  CREATE_EXTERNAL_EVENTS("""
    mutation InsertExternalEvents($objects: [external_event_insert_input!]!) {
      insertExternalEvents: insert_external_event(objects: $objects) {
        returning {
           key
        }
      }
    }"""),
  CREATE_EXTERNAL_SOURCE("""
    mutation InsertExternalSource($object: external_source_insert_input!) {
      insertExternalSource: insert_external_source_one(object: $object) {
        key
      }
    }"""),
  CREATE_EXTERNAL_SOURCE_TYPE("""
    mutation CreateExternalSourceType($sourceType: external_source_type_insert_input!) {
      createExternalSourceType: insert_external_source_type_one(object: $sourceType) {
        name
      }
    }"""),
  CREATE_DERIVATION_GROUP("""
    mutation CreateDerivationGroup($derivationGroup: derivation_group_insert_input!) {
      createDerivationGroup: insert_derivation_group_one(object: $derivationGroup) {
        name
      }
    }"""),
  CREATE_MISSION_MODEL("""
    mutation CreateMissionModel($model: mission_model_insert_input!) {
      insert_mission_model_one(object: $model) {
        id
      }
    }"""),
  CREATE_MOCK_COMMAND_DICTIONARY("""
    mutation CreateMockCommandDictionary($cdict: command_dictionary_insert_input!) {
      dictionary: insert_command_dictionary_one(object: $cdict) {
        id
      }
    }"""),
  CREATE_REAL_DICTIONARY("""
   mutation putDictionary($dictionary: String!) {
      dict: uploadDictionary(dictionary: $dictionary, persistDictionaryToFilesystem: false) {
        command
        parameter
        channel
      }
   }"""),
  CREATE_PARCEL("""
    mutation CreateParcel($parcel: parcel_insert_input!) {
      parcel: insert_parcel_one(object: $parcel) {
        id
      }
    }"""),
  CREATE_PLAN("""
    mutation CreatePlan($plan: plan_insert_input!) {
      insert_plan_one(object: $plan) {
        id
        revision
      }
    }"""),
  CREATE_PLAN_DERIVATION_GROUP("""
    mutation CreatePlanDerivationGroup($source: plan_derivation_group_insert_input!) {
      planExternalSourceLink: insert_plan_derivation_group_one(object: $source) {
        derivation_group_name
      }
    }"""),
  CREATE_SCHEDULING_SPEC_GOAL("""
    mutation CreateSchedulingSpecGoal($spec_goal: scheduling_specification_goals_insert_input!) {
      insert_scheduling_specification_goals_one(object: $spec_goal) {
        goal_id
        goal_invocation_id
        priority
        specification_id
      }
    }"""),
  CREATE_SCHEDULING_SPEC_GOAL_INVOCATION("""
    mutation CreateSchedulingSpecGoalInvocation($goal_id: Int!, $specification_id: Int!) {
      insert_scheduling_specification_goals_one(object: {goal_id: $goal_id, specification_id: $specification_id}) {
        goal_id
        goal_invocation_id
        priority
      }
    }"""),
  CREATE_SEQUENCE("""
    mutation CreateExpansionSequence($seq_id: String!, $simulation_dataset_id: Int!) {
      sequence: insert_sequence_one(object: { seq_id: $seq_id, simulation_dataset_id: $simulation_dataset_id }) {
        seq_id
      }
    }"""),
  CREATE_SEQUENCE_TEMPLATE("""
    mutation CreateSequenceTemplate(
      $name: String!,
      $parcelId: Int!,
      $modelId: Int!,
      $activityTypeName: String!,
      $language: String!,
      $templateDefinition: String!
    ) {
      template: addTemplate(
        name: $name,
        parcelId: $parcelId,
        modelId: $modelId,
        activityTypeName: $activityTypeName,
        language: $language,
        templateDefinition: $templateDefinition
      ) {
        id
      }
    }"""),
  CREATE_USER("""
    mutation createUser($user: users_insert_input!, $allowed_roles: [users_allowed_roles_insert_input!]!) {
      insert_users_one(object: $user) {
        default_role
        username
      }
      insert_users_allowed_roles(objects: $allowed_roles) {
        returning {
          allowed_role
          username
        }
      }
    }"""),
  DELETE_ACTIVITY_DIRECTIVE("""
    mutation DeleteActivityDirective($id: Int!, $plan_id: Int!) {
      delete_activity_directive_by_pk(id: $id, plan_id: $plan_id) {
        id
      }
    }"""),
  DELETE_CONSTRAINT("""
    mutation DeleteConstraint($id: Int!) {
      delete_constraint_specification(where: {constraint_id: {_eq: $id}}){
        affected_rows
      }
      delete_constraint_model_specification(where: {constraint_id: {_eq: $id}}){
        affected_rows
      }
      delete_constraint_metadata_by_pk(id: $id) {
        id
      }
    }"""),
  DELETE_CONSTRAINT_FROM_PLAN_SPEC("""
    mutation DeleteConstraint($invocationId: Int!) {
      delete_constraint_specification_by_pk(invocation_id: $invocationId) {
        invocation_id
      }
    }"""),
  DELETE_DERIVATION_GROUP("""
    mutation DeleteDerivationGroup($name: String!) {
      deleteDerivationGroup: delete_derivation_group(where: { name: { _eq: $name } }) {
        returning {
          name
        }
      }
    }"""),
  DELETE_EXTERNAL_DATASET("""
    mutation deleteExtProfile($plan_id: Int!, $dataset_id: Int!) {
      delete_plan_dataset_by_pk(plan_id:$plan_id, dataset_id:$dataset_id) {
        dataset_id
      }
    }"""),
  DELETE_EXTERNAL_EVENT_TYPE("""
    mutation DeleteExternalEventType($name: String!) {
      deleteExternalEventType: delete_external_event_type_by_pk(name: $name) {
        name
      }
    }"""),
  DELETE_EXTERNAL_SOURCE("""
    mutation DeleteExternalSource($derivationGroupName: String!, $sourceKey: String!) {
      deleteExternalSource: delete_external_source_by_pk(derivation_group_name: $derivationGroupName, key: $sourceKey) {
        key
      }
    }"""),
  DELETE_EXTERNAL_EVENTS_BY_SOURCE("""
   mutation DeleteExternalEventsBySource($externalSourceKey: String!, $derivationGroupName: String!) {
     deleteExternalEventsBySource: delete_external_event(where: {_and: [{source_key: {_eq: $externalSourceKey}}, {derivation_group_name: {_eq: $derivationGroupName}}]}) {
       returning {
         key
       }
     }
   }"""),
  DELETE_EXTERNAL_SOURCE_TYPE("""
    mutation DeleteExternalSourceType($name: String!) {
      deleteExternalSourceType: delete_external_source_type_by_pk(name: $name) {
        name
      }
    }"""),
  DELETE_MISSION_MODEL("""
    mutation DeleteModel($id: Int!) {
      delete_mission_model_by_pk(id: $id) {
        id
      }
    }"""),
  DELETE_CHANNEL_DICTIONARY("""
    mutation DeleteChannelDictionary($id: Int!) {
      delete_channel_dictionary_by_pk(id: $id) {
        id
      }
    }"""),
  DELETE_COMMAND_DICTIONARY("""
    mutation DeleteCommandDictionary($id: Int!) {
      delete_command_dictionary_by_pk(id: $id) {
        id
      }
    }"""),
  DELETE_PARAMETER_DICTIONARY("""
    mutation DeleteParameterDictionary($id: Int!) {
      delete_parameter_dictionary_by_pk(id: $id) {
        id
      }
    }"""),
  DELETE_PARCEL("""
    mutation DeleteParcel($id: Int!) {
      delete_parcel_by_pk(id: $id) {
        id
      }
    }"""),
  DELETE_PLAN("""
    mutation DeletePlan($id: Int!) {
      deletePlan: delete_plan_by_pk(id: $id) {
        id
      }
      deleteSchedulingSpec: delete_scheduling_specification(where: { plan_id: { _eq: $id } }) {
        returning {
          id
        }
      }
      deleteSimulation: delete_simulation(where: { plan_id: { _eq: $id } }) {
        returning {
          id
        }
      }
      deleteConstraintSpec: delete_constraint_specification(where: {plan_id: {_eq: $id}}){
        returning {
          constraint_id
          constraint_revision
        }
      }
    }"""),
  DELETE_PLAN_DERIVATION_GROUP("""
    mutation DeletePlanExternalSource($derivationGroupName: String!, $planId: Int!) {
      planDerivationGroupLink: delete_plan_derivation_group_by_pk(derivation_group_name: $derivationGroupName, plan_id: $planId) {
        derivation_group_name
      }
    }"""),
  DELETE_SCHEDULING_GOAL("""
    mutation DeleteSchedulingGoal($goalId: Int!) {
      delete_scheduling_specification_goals(where: {goal_id: {_eq: $goalId}}){
        affected_rows
      }
      delete_scheduling_goal_metadata_by_pk(id: $goalId) {
        name
      }
    }"""),
  DELETE_SEQUENCE("""
    mutation DeleteSequence($seqId: String!, $simDatasetId: Int!) {
      delete_sequence_by_pk(seq_id: $seqId, simulation_dataset_id: $simDatasetId) {
        seq_id
      }
    }"""),
  DELETE_SEQUENCE_TEMPLATE("""
    mutation DeleteSeqTemplate($templateId: Int!) {
      delete_sequence_template_by_pk(id: $templateId) {
        id
      }
    }"""),
  DELETE_SIMULATION_PRESET("""
    mutation DeleteSimPreset($templateId: Int!) {
      delete_simulation_template_by_pk(id: $templateId) {
        id
      }
    }"""),
  DELETE_USER("""
    mutation deleteUser($username: String!) {
      delete_users_by_pk(username: $username) {
        username
        default_role
      }
    }"""),
  EXPAND_ALL_SEQ_TEMPLATES("""
    mutation expandSeqTemplates(
      $simulationDatasetId: Int!,
      $seqIds: [String!]!,
      $force: Boolean,
      $reason: String
    ) {
      expandAllTemplates(
        simulationDatasetId: $simulationDatasetId,
        seqIds: $seqIds,
        force: $force,
        reason: $reason
      ) {
        expandedSequencesBySeqId
        success
        id
      }
    }"""),
  EXTEND_EXTERNAL_DATASET("""
    mutation extendExternalDataset($dataset_id: Int!, $profile_set: ProfileSet!) {
      extendExternalDataset(
        datasetId: $dataset_id
        profileSet: $profile_set
      ) {
        datasetId
      }
    }"""),
  GET_ACTIVITY_TYPES("""
    query GetActivityTypes($missionModelId: Int!) {
      activity_type(where: {model_id: {_eq: $missionModelId}}, order_by: {name: asc}) {
        name
        parameters
        computed_attributes_value_schema
        subsystem:subsystem_tag {
          name
        }
        description
      }
    }"""),
  GET_CONSTRAINT_REQUEST("""
    query getConstraintRequest($request_id: Int!) {
      constraint_request: constraint_request_by_pk(id: $request_id) {
        id
        plan_id
        simulation_dataset_id
        constraints_run {
          constraint_invocation_id
          order
          results {
            id
            constraint_id
            constraint_revision
            simulation_dataset_id
            arguments
            results
            errors
          }
        }
      }
    }"""),
  GET_EFFECTIVE_ACTIVITY_ARGUMENTS_BULK("""
    query GetEffectiveActivityArgumentsBulk($modelId: Int!, $activities: [EffectiveArgumentsInput!]!) {
      getActivityEffectiveArgumentsBulk(
        missionModelId: $modelId,
        activities: $activities
      ) {
        typeName
        arguments
        errors
        success
      }
    }"""),
  GET_EFFECTIVE_PROCEDURAL_GOALS_ARGUMENTS_BULK("""
    query GetSchedulingProcedureEffectiveArgumentsBulk($arguments: [ProcedureEffectiveArgumentsInput!]!) {
      getSchedulingProcedureEffectiveArgumentsBulk(
        arguments: $arguments
      ) {
        success
        arguments
        errors
        id
      }
    }"""),
  GET_EFFECTIVE_PROCEDURAL_CONSTRAINTS_ARGUMENTS_BULK("""
    query GetConstraintProcedureEffectiveArgumentsBulk($arguments: [ProcedureEffectiveArgumentsInput!]!) {
      getConstraintProcedureEffectiveArgumentsBulk(
        arguments: $arguments
      ) {
        success
        arguments
        errors
        id
      }
    }"""),
  GET_ACTIVITY_VALIDATIONS("""
    query GetActivityValidations($planId: Int!) {
      activity_directive_validations(where: {plan_id: {_eq: $planId}}) {
        status
        validations
        plan_id
        last_modified_arguments_at
        directive_id
      }
    }"""),
  GET_EFFECTIVE_MODEL_ARGUMENTS("""
    query GetEffectiveModelArguments($modelId: Int!, $modelArgs: ModelArguments!) {
      getModelEffectiveArguments(missionModelId: $modelId, modelArguments: $modelArgs) {
        arguments
        errors
        success
      }
    }"""),
  GET_EXTERNAL_DATASET("""
    query getExternalDataset($plan_id: Int!, $dataset_id: Int!) {
      externalDataset: plan_dataset_by_pk(plan_id:$plan_id, dataset_id:$dataset_id) {
        plan_id
        dataset_id
        simulation_dataset_id
        offset_from_plan_start
        dataset {
          profiles(distinct_on:[], order_by: { name: asc }) {
            name
            profile_segments(distinct_on: []) {
              start_offset
              is_gap
              dynamics
            }
          }
        }
      }
    }"""),
  GET_TEMPLATE_EXPANSION_REQUEST("""
    query GetTemplateExpansionRequest($requestId: Int!) {
      request: template_expansion_request_by_pk(id: $requestId) {
        id
        seq_ids
        simulation_dataset_id
        request_reason
        force

        requested_by
        requested_at
        constraint_request_id

        success
        reason
        suppressed_warnings

        results {
          id
          seq_id
          simulation_dataset_id
          expanded_template
        }
      }
    }"""),
  GET_EXPANDED_TEMPLATES("""
    query GetExpandedTemplates($simDatasetId: Int!, $seqId: String!) {
      templates: expanded_templates(where: {_and: {simulation_dataset_id: {_eq: $simDatasetId}, seq_id: {_eq: $seqId}}}) {
        id
        seq_id
        simulation_dataset_id
        expanded_template
        created_at
      }
    }"""),
  GET_MODEL_EVENT_LOGS("""
    query getModelLogs($modelId: Int!) {
      mission_model: mission_model_by_pk(id:$modelId) {
        id
        name
        version
        refresh_activity_type_logs(order_by: {created_at: desc}) {
          triggering_user
          pending
          delivered
          success
          tries
          created_at
          status
          error
          error_message
          error_type
        }
        refresh_model_parameter_logs(order_by: {created_at: desc}) {
          triggering_user
          pending
          delivered
          success
          tries
          created_at
          status
          error
          error_message
          error_type
        }
        refresh_resource_type_logs(order_by: {created_at: desc}) {
          triggering_user
          pending
          delivered
          success
          tries
          created_at
          status
          error
          error_message
          error_type
        }
      }
    }"""),
  GET_PLAN("""
    query GetPlan($id: Int!) {
      plan: plan_by_pk(id: $id) {
        activity_directives {
          arguments
          id
          plan_id
          startOffset: start_offset
          type
          name
          anchorId: anchor_id
          anchoredToStart: anchored_to_start
        }
        constraint_specification {
          constraint_id
          constraint_revision
          constraint_metadata{
            name
            description
          }
          constraint_definition {
            definition
          }
        }
        duration
        id
        model: mission_model {
          activityTypes: activity_types {
            name
            parameters
          }
          id
          parameters {
            parameters
          }
        }
        name
        revision
        scheduling_specification {
          id
        }
        simulations {
          arguments
          id
          simulation_start_time
          simulation_end_time
          template: simulation_template {
            arguments
            description
            id
          }
        }
        startTime: start_time
      }
    }"""),
  GET_PLAN_REVISION("""
    query GetPlanRevision($id: Int!) {
      plan: plan_by_pk(id: $id) {
        revision
      }
    }"""),
  GET_PLAN_IMPORT_REQUEST("""
    query PlanImportRequest($id: Int!) {
      importRequest: plan_import_request_by_pk(id: $id) {
        id
        plan_id
        model_id
        status
        reason
      }
    }"""),
  GET_PROFILES("""
    query GetProfiles($datasetId: Int!){
      profile(where: {dataset_id: {_eq: $datasetId}}) {
        name
        profile_segments {
          dynamics
          is_gap
          start_offset
        }
    }
    }"""),
  GET_RESOURCE_TYPES("""
    query GetResourceTypes($missionModelId: Int!) {
      resource_type(where: {model_id: {_eq: $missionModelId}}, order_by: {name: asc}) {
        name
        schema
      }
    }"""),
  GET_ROLE_ACTION_PERMISSIONS("""
    query getRolePermissions($role: user_roles_enum!){
      permissions: user_role_permission_by_pk(role: $role) {
        action_permissions
      }
    }"""),
  GET_SCHEDULING_DSL_TYPESCRIPT("""
    query GetSchedulingDslTypeScript($missionModelId: Int!, $planId: Int) {
      schedulingDslTypescript(missionModelId: $missionModelId, planId: $planId) {
        reason
        status
        typescriptFiles {
          filePath
          content
        }
      }
    }"""),
  GET_SCHEDULING_REQUEST("""
    query GetSchedulingRequest($analysisId: Int!) {
      scheduling_request_by_pk(analysis_id: $analysisId) {
        specification_id
        specification_revision
        analysis_id
        canceled
        reason
        status
      }
    }"""),
  GET_SCHEDULING_SPECIFICATION_ID("""
    query GetSchedulingSpec($planId: Int!) {
      scheduling_spec: scheduling_specification(where: {plan_id: {_eq: $planId}}) {
        id
      }
    }"""),
  GET_SCHEDULING_SPECIFICATION_GOALS("""
    query GetSchedulingSpecGoals($specId: Int!) {
      goals: scheduling_specification_goals(where: {specification_id: {_eq: $specId}}) {
        goal_id
      }
    }"""),
  GET_SIMULATION_CONFIGURATION("""
    query GetSimConfig($planId: Int!) {
      sim_config: simulation(where: {plan_id: {_eq:$planId}}) {
        id
        revision
        plan_id
        simulation_template_id
        arguments
        simulation_start_time
        simulation_end_time
      }
    }"""),
  GET_SIMULATION_DATASET("""
    query GetSimulationDataset($id: Int!) {
      simulationDataset: simulation_dataset_by_pk(id: $id) {
        id
        status
        reason
        canceled
        dataset_id
        simulation_start_time
        simulation_end_time
        simulated_activities {
          activity_directive { id }
          duration
          start_time
          start_offset
          parent_id
          type: activity_type_name
          id
        }
      }
    }"""),
  GET_SIMULATION_DATASET_BY_DATASET_ID("""
    query GetSimulationDataset($id: Int!) {
      simulation_dataset(where: {dataset_id: {_eq: $id}}) {
        id
        status
        reason
        canceled
        dataset_id
        simulation_start_time
        simulation_end_time
        simulated_activities {
          activity_directive { id }
          duration
          start_time
          start_offset
          parent_id
          type: activity_type_name
          id
        }
      }
    }"""),
  GET_SIMULATION_ID("""
    query getSimulationId($plan_id: Int!) {
      simulation: simulation(where: {plan_id: {_eq: $plan_id}}) {
        id
      }
    }"""),
  GET_TOPIC_EVENTS("""
    query GetTopicsEvents($datasetId: Int!) {
      topic(where: {dataset_id: {_eq: $datasetId}}) {
        name
        value_schema
        events {
          causal_time
          real_time
          topic_index
          transaction_index
          value
        }
      }
    }"""),
  INSERT_CONSTRAINT("""
    mutation InsertConstraint($constraint: constraint_definition_insert_input!) {
      constraint: insert_constraint_definition_one(object: $constraint) {
        constraint_id
      }
    }"""),
  INSERT_MODEL_SPEC_CONSTRAINT("""
    mutation insertConstraintAssignToModelSpec($constraint: constraint_model_specification_insert_input!) {
      constraint: insert_constraint_model_specification_one(object: $constraint){
        constraint_id
        invocation_id
      }
    }"""),
  INSERT_PLAN_SPEC_CONSTRAINT("""
    mutation insertConstraintAssignToPlanSpec($constraint: constraint_specification_insert_input!) {
      constraint: insert_constraint_specification_one(object: $constraint){
        constraint_id
        invocation_id
      }
    }"""),
  INSERT_PROFILE("""
    mutation insertProfile($datasetId: Int!, $duration:interval, $name:String, $type:jsonb){
      insert_profile_one(object: {dataset_id: $datasetId, duration: $duration, name: $name, type: $type}) {
        id
      }
    }"""),
  INSERT_PROFILE_SEGMENTS("""
    mutation insertProfileSegment($segments: [profile_segment_insert_input!]!){
      insert_profile_segment(objects: $segments){
        affected_rows
      }
    }"""),
  INSERT_SIMULATION_DATASET("""
    mutation InsertSimulationDataset($simulationDataset:simulation_dataset_insert_input!){
      simulation_dataset: insert_simulation_dataset_one(object: $simulationDataset) {
        dataset_id
      }
    }"""),
  INSERT_SIMULATION_TEMPLATE("""
    mutation CreateSimulationTemplate($simulationTemplate: simulation_template_insert_input!) {
      template: insert_simulation_template_one(object: $simulationTemplate) {
        id
      }
    }"""),
  INSERT_SPAN("""
    mutation InsertSpan($span: span_insert_input!){
      span: insert_span_one(object: $span) {
        span_id
      }
    }"""),
  INSERT_SEQUENCE_FILTER("""
    mutation InsertSequenceFilter($definition: sequence_filter_insert_input!) {
      sequenceFilter: insert_sequence_filter_one(object: $definition) {
        id
      }
    }"""),
  SCHEDULE("""
    query Schedule($specificationId: Int!) {
      schedule(specificationId: $specificationId){
        reason
        status
        analysisId
        datasetId
      }
    }"""),
  SIMULATE("""
    query Simulate($plan_id: Int!) {
      simulate(planId: $plan_id){
        status
        reason
        simulationDatasetId
      }
    }"""),
  SIMULATE_FORCE("""
    query SimulateForce($plan_id: Int!, $force: Boolean) {
      simulate(planId: $plan_id, force: $force){
        status
        reason
        simulationDatasetId
      }
    }"""),
  UPDATE_ACTIVITY_DIRECTIVE_ARGUMENTS("""
    mutation updateActivityDirectiveArguments($id: Int!, $plan_id: Int!, $arguments: jsonb!) {
      updateActivityDirectiveArguments: update_activity_directive_by_pk(
        pk_columns: {id: $id, plan_id: $plan_id},
        _set: {arguments: $arguments}
      ) {
        id
      }
  }"""),
  UPDATE_CONSTRAINT("""
    mutation updateConstraint($constraintId: Int!, $constraintDefinition: String!) {
      constraint: insert_constraint_definition_one(object: {constraint_id: $constraintId, definition: $constraintDefinition}) {
        definition
        revision
      }
    }"""),
  UPDATE_CONSTRAINT_SPEC_VERSION("""
      mutation updateConstraintSpecVersion($invocation_id: Int!, $constraint_revision: Int!) {
        update_constraint_specification_by_pk(
          pk_columns: {invocation_id: $invocation_id},
          _set: {constraint_revision: $constraint_revision}
        ) {
          plan_id
          constraint_id
          constraint_revision
          enabled
        }
      }"""),
  UPDATE_CONSTRAINT_SPEC_ENABLED("""
      mutation updateConstraintSpecVersion($invocation_id: Int!, $enabled: Boolean!) {
        update_constraint_specification_by_pk(
          pk_columns: {invocation_id: $invocation_id},
          _set: {enabled: $enabled}
        ) {
          plan_id
          constraint_id
          invocation_id
          constraint_revision
          enabled
        }
      }"""),
  UPDATE_GOAL_DEFINITION("""
    mutation updateGoalDefinition($goal_id: Int!, $definition: String!) {
      definition: insert_scheduling_goal_definition_one(object: {goal_id: $goal_id, definition: $definition}) {
        revision
      }
    }"""),
  UPDATE_ROLE_ACTION_PERMISSIONS("""
    mutation updateRolePermissions($role: user_roles_enum!, $action_permissions: jsonb!) {
      permissions: update_user_role_permission_by_pk(
        pk_columns: {role: $role},
        _set: {action_permissions: $action_permissions})
      {
        action_permissions
      }
    }"""),
  UPDATE_SCHEDULING_SPEC_GOALS_ARGUMENTS("""
		mutation updateSchedulingSpecGoalArguments($goal_invocation_id: Int!, $arguments: jsonb!) {
			update_scheduling_specification_goals_by_pk(
			  pk_columns: {goal_invocation_id: $goal_invocation_id},
			  _set: {arguments: $arguments})
			{
				goal_revision
				arguments
			}
		}"""),
  UPDATE_CONSTRAINT_ARGUMENTS("""
    mutation updateConstraintArguments($invocation_id: Int!, $arguments: jsonb!) {
      update_constraint_specification_by_pk(pk_columns: {invocation_id: $invocation_id}, _set: {arguments: $arguments}) {
          arguments
      }
    }"""),
  UPDATE_MODEL_EXECUTABLE("""
     mutation updateModelExecutable($modelId: Int!, $executable: Boolean!) {
       update_mission_model_by_pk(
         pk_columns: {id: $modelId},
         _set: {is_executable: $executable})
       {
           id,
           is_executable
       }
     }"""),
  UPDATE_PLAN_READONLY("""
     mutation updatePlanReadOnly($planId: Int!, $readOnly: Boolean!) {
       update_plan_by_pk(
         pk_columns: {id: $planId},
         _set: {is_read_only: $readOnly})
       {
           id,
           is_read_only
       }
     }"""),
  UPDATE_SCHEDULING_SPEC_GOALS_ENABLED("""
		mutation updateSchedulingSpecGoalVersion($goal_invocation_id: Int!, $enabled: Boolean!) {
			update_scheduling_specification_goals_by_pk(
			  pk_columns: {goal_invocation_id: $goal_invocation_id},
			  _set: {enabled: $enabled})
			{
				goal_revision
				enabled
			}
		}"""),
  UPDATE_SCHEDULING_SPEC_GOALS_VERSION("""
		mutation updateSchedulingSpecGoalVersion($goal_invocation_id: Int!, $goal_revision: Int!) {
			update_scheduling_specification_goals_by_pk(
				pk_columns: {goal_invocation_id: $goal_invocation_id},
				_set: {goal_revision: $goal_revision})
			{
				goal_revision
				enabled
			}
		}"""),
  UPDATE_SCHEDULING_SPECIFICATION_PLAN_REVISION("""
    mutation updateSchedulingSpec($planId: Int!, $planRev: Int!) {
      update_scheduling_specification(
        where: {plan_id: {_eq: $planId}},
        _set: {plan_revision: $planRev})
      {
        affected_rows
      }
    }"""),
  UPDATE_SIMULATION_ARGUMENTS("""
    mutation updateSimulationArguments($plan_id: Int!, $arguments: jsonb!) {
      update_simulation(where: {plan_id: {_eq: $plan_id}},
      _set: { arguments: $arguments }) {
        affected_rows
       }
    }"""),
  UPDATE_SIMULATION_BOUNDS("""
    mutation updateSimulationBounds($plan_id: Int!, $simulation_start_time: timestamptz!, $simulation_end_time: timestamptz!) {
      update_simulation(where: {plan_id: {_eq: $plan_id}},
      _set: {
        simulation_start_time: $simulation_start_time,
        simulation_end_time: $simulation_end_time}) {
        affected_rows
       }
    }"""),
  UPDATE_SIMULATION_STATUS("""
    mutation updateSimulationBounds($simulationDatasetId: Int!, $status: request_status!) {
      update_simulation_dataset_by_pk(pk_columns: {id: $simulationDatasetId}, _set: {status: $status}) {
        id
        status
      }
    }""");
  public final String query;
  GQL(String query) {
    this.query = query;
  }
}
