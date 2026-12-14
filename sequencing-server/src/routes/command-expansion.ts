import type {Context} from '../app.js';
import {db, graphqlClient} from '../app.js';
import express, {Request, Response} from 'express';
import getLogger from '../utils/logger.js';
import {getUsername} from '../utils/hasura.js';
import type {SimulatedActivity} from '../lib/batchLoaders/simulatedActivityBatchLoader.js';
import {Mustache} from '../lib/mustache/util/index.js';
import {seqnBuilder} from '../builders/seqnBuilder.js';
import type {ExpandedActivity, SeqBuilder} from '../types/seqBuilder.js';
import {applyActivityLayerFilter} from '../lib/filters/utilities.js';
import {convertDoyToYmd} from '../lib/mustache/util/time.js';
import {stringifyActivity} from '../lib/mustache/util/activity.js';
import {stolBuilder} from '../builders/stolBuilder.js';
import {concatBuilder} from "../builders/concatBuilder.js";
import {SequencingLanguage} from '../lib/mustache/enums/language.js';
import {gql} from 'graphql-request';
import {ErrorType, ErrorWithStatusCode, type HasuraFormattedError} from "../utils/ErrorWithStatusCode.js";

const logger = getLogger('app');

export const commandExpansionRouter = express.Router();

commandExpansionRouter.post('/assign-activities-by-filter', async (req, res, next) => {
  /**
   * ARGUMENTS
   * {
   *    filterId: Int!,
   *    simulationDatasetId: Int!,
   *    seqId: String!
   *    timeRangeStart: String!,
   *    timeRangeEnd: String!
   * }
   */

  // 1. Grab filterId, simulationDatasetId, seqId (for later); load the filter and set of simulated activities
  const context: Context = res.locals['context'];

  const filterId = req.body.input.filterId as number;
  const simulationDatasetId = req.body.input.simulationDatasetId as number;
  const seqId = req.body.input.seqId as string;
  const timeRangeStart = Temporal.Instant.from(convertDoyToYmd(req.body.input.timeRangeStart));
  const timeRangeEnd = Temporal.Instant.from(convertDoyToYmd(req.body.input.timeRangeEnd));

  // Verify that timeRangeStart < timeRangeEnd
  if (timeRangeStart.epochMicroseconds > timeRangeEnd.epochMicroseconds) {
    throw new ErrorWithStatusCode(
        `Provided start time (${timeRangeStart.toString()}) greater than end time (${timeRangeEnd.toString()}) for filtration.`,
        400,
        ErrorType.VALIDATION
    );
  }

  const [simulatedActivities, sequenceFilter] = await Promise.all([
    context.simulatedActivitiesDataLoader.load({ simulationDatasetId }),
    context.sequenceFilterDataLoader.load({ filterId })
  ]);

  // 2. Evaluate the filter, creating a set of filtered, simulated activities
  let filteredActivities: SimulatedActivity<Record<string, unknown>, Record<string, unknown>>[] = applyActivityLayerFilter(sequenceFilter.filter, simulatedActivities, timeRangeStart, timeRangeEnd);

  // Raise if no activities found using the filter
  if (filteredActivities.length == 0) {
    throw new ErrorWithStatusCode(
        `No activity types found that match filter \'${sequenceFilter.name}\' [id=${sequenceFilter.id}]`,
        400,
        ErrorType.BAD_FILTER
    );
  }

  // 3. Create new entries in sequencing.seqeunce_to_simulated_activity for just the filtered, simulated activities and the passed-in seqId
  let rows: any[] = [];
  try {
    rows = await db.query(`
      insert into sequencing.sequence_to_simulated_activity (simulated_activity_id, simulation_dataset_id, seq_id)
      select simulated_activity_id, $2::int, $3::text
      from unnest($1::int[]) as activities(simulated_activity_id);
    `, [
      filteredActivities.map(entry => entry.id),
      simulationDatasetId,
      seqId
    ]).then(result => result.rows);
  } catch (e) {
    if (e instanceof Error) {
      throw new ErrorWithStatusCode(
          e.message,
          500,
          ErrorType.DATABASE
      )
    }
  }
  if (rows.length < 1) {
    throw new ErrorWithStatusCode(
        `Entries failed to be created for filtered activities.`,
        500,
        ErrorType.DATABASE);
  }
  logger.info(`POST /command-expansion/assign-activities-by-filter: Inserted entries for filtered activities.`);

  //    3c. Return
  res.status(200).json({
    success: true
  });
  return next();
})

commandExpansionRouter.post('/put-template', async (req, res, next) => {
  const name = req.body.input.name as string;
  const parcelId = req.body.input.parcelId as number | null;
  const modelId = req.body.input.modelId as number | null;
  const activityTypeName = req.body.input.activityTypeName as string;
  let language = req.body.input.language as SequencingLanguage;
  const username = getUsername(req.body.session_variables, req.headers.authorization);

  // if this makes use of helpers, which is possible, there's no easy way to verify this is valid mustache without
  //    getting accurate sample input.
  //    i.e. if I have a template "CMD {{ data }} " and pass it input={}, I'll get "CMD ", without error. BUT
  //         if I have a template "CMD WHEN={{ clean-date date }}" and pass it input={}, I'll get a failure.
  //    Since this cannot be anticipated ahead of time, we don't pre-compile/verify here.
  const templateDefinition = req.body.input.templateDefinition as string;

  if (modelId == null || parcelId == null) {
    res.status(500).json({ errors: ["Must include parcelId and authoringMissionModelId."] });
    return next();
  }
  if (["stol", "seqn", "text"].indexOf(language.toLowerCase()) === -1) {
    res.status(500).json({ errors: [`Invalid language ${language}; must be "STOL", "SeqN", or "Text".`] });
    return next();
  }

  if (language.toLowerCase() === "stol") language = SequencingLanguage.STOL;
  if (language.toLowerCase() === "seqn") language = SequencingLanguage.SEQN;
  if (language.toLowerCase() === "text") language = SequencingLanguage.TEXT;

  let rows: any[] = [];
  try {
    rows = await db.query(
        `
          insert into sequencing.sequence_template (name, model_id, parcel_id, template_definition, activity_type,
                                                    language, owner)
          values ($1, $2, $3, $4, $5, $6, $7)
          returning id;
        `,
        [name, modelId, parcelId, templateDefinition, activityTypeName, language, username],
    ).then(result => result.rows);
  } catch (e) {
    if (e instanceof Error) {
      throw new ErrorWithStatusCode(
          e.message,
          500,
          ErrorType.DATABASE
      )
    }
  }

  if (rows.length < 1) {
    throw new ErrorWithStatusCode(`No template was updated in the database`, 500, ErrorType.DATABASE);
  }

  const id = rows[0].id;
  logger.info(`POST /put-template: Updated template in the database: id=${id}`);

  res.status(200).json({ id });
  return next();
});

commandExpansionRouter.post('/expand-all-sequence-templates', async (req, res, next) => {
  /**
   * ARGUMENTS
   * {
   *    simulationDatasetId: Int!,
   *    seqIds: [Int!]!,
   *    force: Boolean,
   *    reason: String
   * }
   */
  const context: Context = res.locals['context'];

  //  0. Extract inputs from request
  // needed to uniquely identify sequence templates, along with activity type
  const inputs: TemplateExpansionInputs = {
    seqIds: (req.body.input.seqIds as string[]).filter((val, index, arr) => arr.indexOf(val) == index), // remove duplicates, if they're even possible
    simulationDatasetId: req.body.input.simulationDatasetId as number,
    requestedBy: getUsername(req.body.session_variables, req.headers.authorization),
    requestReason: req.body.input.reason as string,
    force: req.body.input.force !== undefined ? (req.body.input.force as boolean) : false
  };

  const seqMetadata = {
    simulationDatasetId
  }

  //  1. State Validation
  //  1a. Determine that the Simulation status is "success"
  //    We may not run command expansion against an incomplete (including pending/canceled) or failed simulation
  const { simulation_dataset  } = await graphqlClient.request<{
    simulation_dataset: {
      model_id: number,
      status: string,
      canceled: boolean,
      simulation_specification: {
        sim_spec_id: number,
        plan_id: number
      }
    }
  }>(
      gql`
      query GetSimulationStatus($id: Int!) {
        simulation_dataset: simulation_dataset_by_pk(id: $id) {
          model_id
          status
          canceled
          simulation_specification: simulation {
            sim_spec_id: id
            plan_id
          }
        }
      }`,
      { id: simulationDatasetId },
  );

  if(simulation_dataset == null) {
    throw new ErrorWithStatusCode(
        `No such simulation dataset exists with id ${simulationDatasetId}.`,
        404,
        ErrorType.NO_SUCH_SIM_DATASET,
        { simulationDatasetId: simulationDatasetId }
    );
  }

  if(simulation_dataset.canceled) {
    throw new ErrorWithStatusCode(
        `Cannot use simulation dataset ${simulationDatasetId}: Simulation was canceled.`,
        400,
        ErrorType.INVALID_SIM,
        { simulationDatasetId: simulationDatasetId }
    );
  }

  if(simulation_dataset.status !== "success") {
    throw new ErrorWithStatusCode(
        `Cannot use simulation dataset ${simulationDatasetId}: Simulation ` +
        `${simulation_dataset.status == "failed" ? "failed" : "is not complete"}.`,
        400,
        ErrorType.INVALID_SIM,
        { simulationDatasetId : simulationDatasetId, simulationStatus: simulation_dataset.status }
    );
  }

  //  1b. [OPTIONAL] Verify that for the given simulationDatasetId, constraints:
  //      - are up to date (have been run at least once against the simulation dataset)
  //      - have no violations
  //      - have no errors
  if (!force) {
    // We only block on *violations*. We intentionally don't fail on stale sims,
    // unchecked constraints, or constraint errors — only on confirmed violations
    // in the most recent constraint request for this simulation dataset.
    const { constraint_request } = await graphqlClient.request<{
      constraint_request: {
        constraints_run: {
          constraint_invocation_id: number,
          results: {
            constraint_id: number,
            constraint_revision: number,
            arguments: object,
            errors: object[],
            violations: object[]
          }
        }[]
      }[]
    }>(
      gql`
      query GetLatestConstraintViolations($simulationDatasetId: Int!) {
        constraint_request(
          where: {simulation_dataset_id: {_eq: $simulationDatasetId}},
          order_by: {requested_at: desc},
          limit: 1
        ) {
          constraints_run(order_by: {order: asc}) {
            constraint_invocation_id
            results {
              constraint_id
              constraint_revision
              arguments
              errors
              violations: results(path: "violations")
            }
          }
        }
      }
      `,
      { simulationDatasetId },
    );

    // Because of the limit 1, there should be at most 1 object in the "constraint_request" array
    // Regardless, they are ordered by requested time descending, so the first entry is the latest.
    const latestRequest = constraint_request[0];

    // If latestRequest is undefined, there must have been nothing in the "constraint_request" array.
    if (latestRequest === undefined) {
      throw new ErrorWithStatusCode(
          `Cannot run expansion: Constraints have not yet been checked against simulation dataset ${simulationDatasetId}. `+
          `(To skip constraint validation, use the 'force' flag.)`,
          400,
          ErrorType.INVALID_CONSTRAINTS
      );
    }

    // Verify that no constraints had runtime errors
    const numErrors = latestRequest.constraints_run.reduce(
        (total, run) => total + (run.results.errors?.length > 0 ? 1 : 0),
        0
    );
    if (numErrors > 0) {
      throw new ErrorWithStatusCode(
          `Cannot run expansion: ${numErrors} constraint${(numErrors > 1) ? 's' : ''} encountered errors `+
          `in latest constraint run for simulation dataset ${simulationDatasetId}. `+
          `(To skip constraint validation, use the 'force' flag.)`,
          400,
          ErrorType.INVALID_CONSTRAINTS
      );
    }

    // Verify that no constraints had violations
    const numViolations = latestRequest.constraints_run.reduce(
      (total, run) => total + (run.results?.violations?.length ?? 0),
      0,
    );
    if (numViolations > 0) {
      throw new ErrorWithStatusCode(
          `Cannot run expansion: there ${(numViolations > 1) ? 'were' : 'was'} ` +
          `${numViolations} violation${(numViolations > 1) ? 's' : ''} in the latest constraint run for simulation dataset ${simulationDatasetId}. `+
          `(To skip constraint validation, use the 'force' flag.)`,
          400,
          ErrorType.INVALID_CONSTRAINTS
      );
    }

    // Get the id of the latest simulation dataset for this plan.
    // This will always return exactly one value
    const { latest_dataset } = await graphqlClient.request<{
      latest_dataset: [
        {
          id: number
        }
      ]
    }>(
      gql`
      query LatestSimulationDataset($simSpecId: Int!) {
        latest_dataset: simulation_dataset(
          # Get just the latest object
          limit: 1,
          order_by: {id: desc},
          # Filter to just simulations for the same plan (identified by the sim spec id)
          where: {simulation_id: {_eq: $simSpecId}}
        ){
            id
        }
      }`,
      { simSpecId: simulation_dataset.simulation_specification.sim_spec_id },
    );

    /*
     * If simulationDatasetId is the latest simulation dataset, check that the most recent constraints check is up-to-date
     * This is defined as:
     *   - all enabled constraints were checked
     *   - the version of the constraints checked match the version on the spec
     *   - the arguments used on the constraint match the constraint's current arguments
     * This step is skipped if simulationDatasetId refers to a historical dataset, as there is no concept of a
     * constraint specification specifically for a historical simulation dataset.
     */
    if(latest_dataset[0].id === simulationDatasetId) {
      // Get the current constraint specification
      const { constraint_specification } = await graphqlClient.request<{
        constraint_specification: {
          constraint_invocation_id: number,
          constraint_id: number,
          constraint_revision: number,
          arguments: object,
          constraint_metadata: {
            latest_version: [
              { revision: number }
            ]
          }
        }[]
      }>(
          gql`
          query ConstraintSpecification($planId: Int!) {
            constraint_specification(
              order_by: {order: asc},
              where: {_and: {plan_id: {_eq: $planId}, enabled: {_eq: true}}}
            ){
              constraint_invocation_id: invocation_id
              constraint_id
              constraint_revision
              arguments
              # Preemptively get the latest revision for the constraint
              constraint_metadata {
                latest_version: versions(limit: 1, order_by: {revision: desc}) {
                  revision
                }
              }
            }
          }`,
          { planId: simulation_dataset.simulation_specification.plan_id },
      );

      // Flatten constraint revision data, replacing "latest" entries (represented in the DB by a NULL value)
      // with the concrete value of the latest revision
      const concrete_constraint_spec = constraint_specification.flatMap((old_form) => {
        return {
          constraint_invocation_id: old_form.constraint_invocation_id,
          constraint_id: old_form.constraint_id,
          constraint_revision: old_form.constraint_revision == null ?
              old_form.constraint_metadata.latest_version[0].revision
              : old_form.constraint_revision,
          arguments: old_form.arguments
        }
      });

      /*
       * For each constraint run in the latest request, find and remove it from the concrete version of the spec
       * (Filtering the concrete spec in this way means that if the latest constraint run checked every constraint
       *  on the spec plus additional constraints that have since been disabled or removed, those additional
       *  constraints do not block command expansion)
       */
      latestRequest.constraints_run.forEach((constraint) => {
        const index = concrete_constraint_spec.findIndex(
            cc =>
                cc.constraint_invocation_id === constraint.constraint_invocation_id
                && cc.constraint_id === constraint.results.constraint_id
                && cc.constraint_revision === constraint.results.constraint_revision
                // This will theoretically return false if the arguments are in a different order.
                // This is not an issue in practice, however, as they are both coming from jsonb columns in the DB,
                // which automatically sorts the keys (by length and then alphabetically)
                && JSON.stringify(cc.arguments) === JSON.stringify(constraint.results.arguments)
        );
        if(index >= 0) {
          concrete_constraint_spec.splice(index, 1);
        }
      });

      // If there are any constraints left in the concrete spec, then the latest run is not valid
      const uncheckedConstraints = concrete_constraint_spec.length;
      if(uncheckedConstraints > 0) {
        throw new ErrorWithStatusCode(
            `Cannot run expansion: ${uncheckedConstraints} constraint${(uncheckedConstraints > 1) ? 's' : ''} ` +
            `${(uncheckedConstraints > 1) ? 'have' : 'has'} not been checked. ` +
            `(To skip constraint validation, use the 'force' flag.)`,
            400,
            ErrorType.INVALID_CONSTRAINTS,
            { uncheckedConstraints: concrete_constraint_spec }
        );
      }
    }
  }

  //  2. Load simulated activities and templates
  const [sequenceTemplates, filteredSimulatedActivitiesBySeqId] = await Promise.all([
    context.sequenceTemplateDataLoader.load({ modelId: simulation_dataset.model_id }),
    context.simulatedActivityInstanceBySeqIdBatchLoader.loadMany(seqIds.map(seqId => {
      return { simulationDatasetId, seqId }
    }))
  ]);

  //  3. Determine the language being used (SeqN vs. STOL)
  //        Presently, we assume based on a database constraint, that all templates pulled for a given model/parcel combo have
  //        the same language. While this constraint will remain true its exact enforcement and therefore implementation in SQL
  //        and here may be subject to change.
  if (sequenceTemplates.length === 0) {
    throw new ErrorWithStatusCode(
        `No sequence templates found for modelId=(${simulation_dataset.model_id}).`,
        404,
        ErrorType.EXPANSION_RUN_FAILURE,
        { modelId: simulation_dataset.model_id }
    );
  }

  // Check that all languages are the same across all templates for this model
  const languages = sequenceTemplates.map(template => template.language).reduce((previous, current, __, _) => {
    if (previous.includes(current)) {
      return previous;
    }
    else {
      previous.push(current);
      return previous;
    }
  }, [] as string[])

  if (languages.length > 1) {
    throw new ErrorWithStatusCode(
        `Sequence templates found for modelId=(${simulation_dataset.model_id}) using different languages (${languages}).`,
        400,
        ErrorType.EXPANSION_RUN_FAILURE,
        { languages: languages }
    )
  }

  // Select the correct seqBuilder based on language
  let seqBuilder: SeqBuilder<string, string>;
  if (languages[0] === SequencingLanguage.STOL) {
    seqBuilder = stolBuilder
  } else if (languages[0] === SequencingLanguage.SEQN) {
    seqBuilder = seqnBuilder
  } else if (languages[0] === SequencingLanguage.TEXT) {
    seqBuilder = concatBuilder
  } else {
    throw new ErrorWithStatusCode(
        `Unsupported sequence language "${languages[0]}"`,
        400,
        ErrorType.UNSUPPORTED_LANGUAGE,
        { language: languages[0]}
    );
  }

  //  4. Pair seqId/SimulatedActivity lists; aggregate all simulated, filtered, activities
  let seqIdToFilteredActivities: { [seqId: string]: { id: number, startOffset: Temporal.Duration }[] } = {};
  let allFilteredActivities: { [id: number]: SimulatedActivity<Record<string, unknown>, Record<string, unknown>> } = [];

  for (const entry of seqIds.entries()) {
    let index = entry[0]
    let seqId = entry[1]

    // filteredActivities is a list of the SimulatedActivities for the current seqId
    const filteredActivities = filteredSimulatedActivitiesBySeqId[index]
    if (filteredActivities && !(filteredActivities instanceof Error)) {
      // Extract just the id and start offset from each simulated activity
      seqIdToFilteredActivities[seqId] = filteredActivities.map(act => {
        return { id: act.id, startOffset: act.startOffset }
      });

      // Add this simulated activity to allFilteredActivities if it's not already there
      // NOTE: The database schema permits a simulated activity to be associated with multiple seq IDs, even though
      //        there is no way to create that multi-association using the UI. This code will honor the multi-association.
      for (const simulatedActivity of filteredActivities) {
        if (!allFilteredActivities[simulatedActivity.id]) {
          allFilteredActivities[simulatedActivity.id] = simulatedActivity
        }
      }
    }
    else {
      if (!filteredActivities) {
        throw new ErrorWithStatusCode(
          `No activities associated with seqId: ${seqId}.`,
            404,
            ErrorType.EXPANSION_RUN_FAILURE,
            { sequenceId: seqId, filter: seqIdToFilteredActivities[seqId] }
        );
      }
      else {
        throw filteredActivities;
      }
    }
  }

  //  5. Create a list of all activity types that are being used.
  const allActivityTypes: string[] = []
  for (const entry of Object.entries(allFilteredActivities)) {
    const activityTypeName = entry[1].activityTypeName
    if (!allActivityTypes.includes(activityTypeName)) {
      allActivityTypes.push(activityTypeName)
    }
  }

  //  6. Correlate each activity type in use with the compiled template for the given model.
  const activityTypeNameToTemplate: { [name: string]: Mustache } = {}
  for (const sequenceTemplate of sequenceTemplates) {
    let activityTypeName = sequenceTemplate.activity_type;

    // by design, duplicate entries (2 templates for 1 activity type in a given model) are impossible. There is no check for it.
    if (allActivityTypes.includes(activityTypeName)) {
      let definition = sequenceTemplate.template_definition;
      activityTypeNameToTemplate[activityTypeName] = new Mustache(definition);
    }
  }

  //  7. Build ExpandedActivity for each activity, a.k.a., run the template expansion for all activities
  const expandedActivities: {
    [id: number]:
    {
      "status": string,
      "value": ExpandedActivity<string>
    }
  } = {}

  for (const simulatedActivityId of Object.keys(allFilteredActivities).map(Number)) {
    if (allFilteredActivities[simulatedActivityId] && !expandedActivities[simulatedActivityId]) {
      const simulatedActivity = allFilteredActivities[simulatedActivityId];
      if (simulatedActivity === undefined) continue;
      const activityTypeName = simulatedActivity.activityTypeName;
      const currentTemplate = activityTypeNameToTemplate[activityTypeName];

      // If no template for this activity type, just continue
      if (currentTemplate) {
        // NOTE: if I have some gibberish as a variable that's obviously not defined, there will be no error.
        //    i.e. "CMD {{ dsvsdfs }}" expands to "CMD ".
        currentTemplate.setLanguage(languages[0])
        const commandString = currentTemplate.execute(stringifyActivity(simulatedActivity))

        // add to results
        expandedActivities[simulatedActivityId] = {
          value: {
            ...simulatedActivity,
            expansionResult: commandString,
            errors: [] // TODO: pass the errors, once we have the errors, if we even can
          },
          status: "fulfilled" // not sure how failure is gonna work...assuming if the template is bad or something
        }
      }
    }
  }

  // 8. Having expanded each simulated activity, now iterate through each seqId to collect the expanded activities for that seqId
  let expandedSequencesBySeqId: { [seqId: string]: string } = {};
  for (const seqId of Object.keys(seqIdToFilteredActivities)) {
    let filteredActivities = seqIdToFilteredActivities[seqId];
    if (filteredActivities === undefined) continue;
    let sortedActivityInstances = filteredActivities.sort((a, b) => Temporal.Duration.compare(a.startOffset, b.startOffset))
    const sortedSimulatedActivitiesWithCommands: ExpandedActivity<string>[] = sortedActivityInstances.reduce((result: ExpandedActivity<string>[], current) => {
      const expandedActivity = expandedActivities[current.id];
      if (!expandedActivity) {
        // Case: this activity wasn't expanded because we didn't have a template for it
        return result;
      } else {
        result.push(expandedActivity.value);
        return result
      }
    }, [])

    // This is here to easily enable a future feature of allowing the mission to configure their own sequence
    // building. For now, we just use the 'defaultSeqBuilder' until such a feature request is made.
    logger.info(`POST /command-expansion/expand-all-sequence-templates: Building sequence for (${seqId}, dataset ${simulationDatasetId})...`)
    const sequence = seqBuilder(sortedSimulatedActivitiesWithCommands, seqId, seqMetadata, simulationDatasetId);
    logger.info(`POST /command-expansion/expand-all-sequence-templates: Sequence completed for (${seqId}, dataset ${simulationDatasetId}).`)

    expandedSequencesBySeqId[seqId] = sequence;
    let rows: any[] = [];
    try {
      rows = await db.query(
        `
        insert into sequencing.expanded_templates (simulation_dataset_id, seq_id, expanded_template)
          values ($1, $2, $3)
          returning id
    `,
        [simulationDatasetId, seqId, sequence],
      ).then(result => result.rows);
    }
    catch (e) {
      if (e instanceof Error) {
        throw new ErrorWithStatusCode(
            `Database insertion failed with "${e.message}"`,
            500,
            ErrorType.DATABASE,
            undefined,
            e
        )
      } else if (e instanceof String) {
        throw new ErrorWithStatusCode(
            `Database insertion failed with "${e}"`,
            500,
            ErrorType.DATABASE
        )
      } else {
        throw new ErrorWithStatusCode(
            `Database insertion failed with "${JSON.stringify(e)}"`,
            500,
            ErrorType.DATABASE
        )
      }
    }

    if (rows.length < 1) {
      throw new ErrorWithStatusCode(
          `No expanded sequences (templates) were inserted into the database`,
          500,
          ErrorType.DATABASE
      );
    }
    const expandedSequenceId = rows[0].id;
    logger.info(
      `POST /command-expansion/expand-all-sequence-templates: Inserted expanded sequence (templates) to the database: id=${expandedSequenceId}`,
    );
  }

  res.status(200).json({
    success: true,
    expandedSequencesBySeqId
  });

  return next();
});

commandExpansionRouter.use(formatError);

function formatError(err: Error | ErrorWithStatusCode, req: Request, res: Response, _next: any) {
  let formattedError: HasuraFormattedError;
  if(err instanceof ErrorWithStatusCode) {
    formattedError = err.format()
    res.status(err.statusCode)
  } else {
    formattedError = new ErrorWithStatusCode(err.message, 500, ErrorType.INTERNAL, undefined, err).format();
    res.status(500)
  }

  console.error(`${req.method} ${req.path}: ${formattedError}`);
  res.json(formattedError);
}
