import type {Context} from '../app.js';
import {db} from '../app.js';
import express, {Request, Response} from 'express';
import getLogger from '../utils/logger.js';
import {getUsername} from '../utils/hasura.js';
import type {SimulatedActivity} from '../lib/batchLoaders/simulatedActivityBatchLoader.js';
import {applyActivityLayerFilter} from '../lib/filters/utilities.js';
import {convertDoyToYmd} from '../lib/mustache/util/time.js';
import {SequencingLanguage} from '../lib/mustache/enums/language.js';
import {ErrorType, ErrorWithStatusCode, type HasuraFormattedError} from "../utils/ErrorWithStatusCode.js";
import {
  checkSimulationStatus,
  expandSequenceTemplates,
  expandTemplatesPrecheck,
  writeFailedExpansionRequest,
  writeTemplateExpansionResults
} from "../lib/expandAllTemplates.js";
import type {SimulationDataset, TemplateExpansionInputs} from "../types/types.js";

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
    force: req.body.input.force != undefined ? (req.body.input.force as boolean) : false
  };

  let constraintReqId: number | null = null;

  try {
    //  1. State Validation
    //  1a. Determine that the Simulation status is "success"
    //    We may not run command expansion against an incomplete (including pending/canceled) or failed simulation
    const simDataset: SimulationDataset = await checkSimulationStatus(inputs.simulationDatasetId);

    //  1b. [OPTIONAL] Verify that for the given simulationDatasetId, constraints:
    //      - are up to date (have been run at least once against the simulation dataset)
    //      - have no violations
    //      - have no errors
    const { warnings, constraintRequestId } = await expandTemplatesPrecheck(simDataset);

    // If there are warnings and force is not true, report the run as a failure
    if (!inputs.force && warnings.length > 0) {
      const failureReason: HasuraFormattedError = {
        message: "Unable to run template expansion: Preconditions failed. (To bypass precondition warnings, use the 'force' flag.)",
        extensions: {
          type: ErrorType.INVALID_CONSTRAINTS,
          message: "Unable to run template expansion: Preconditions failed. (To bypass precondition warnings, use the 'force' flag.)",
          timestamp: new Date(),
          service: "sequencing_server",
          data: {
            warnings: warnings
          }
        }
      };
      await writeFailedExpansionRequest(inputs, constraintRequestId, failureReason.extensions);
      return res.status(400).json(failureReason);
    }

    // Run expansion and write successful run
    const expandedSequencesBySeqId = await expandSequenceTemplates(context, simDataset, inputs.seqIds);
    const requestId = await writeTemplateExpansionResults(inputs, expandedSequencesBySeqId, constraintRequestId, warnings);
    res.status(200).json({
      success: true,
      id: requestId,
      expandedSequencesBySeqId
    });

    return next();
  } catch (e) {
    // Convert the error to an ErrorWithStatusCode, if needed
    let error: ErrorWithStatusCode;
    if (e instanceof ErrorWithStatusCode) {
      error = e;
    } else if (e instanceof Error) {
      error = new ErrorWithStatusCode(
          e.message,
          500,
          ErrorType.INTERNAL,
          undefined,
          e
      );
    } else {
      error = new ErrorWithStatusCode(
          `Unable to run template expansion: ${JSON.stringify(e)}.`,
          500,
          ErrorType.INTERNAL
      );
    }

    // Report the failure
    const formattedError: HasuraFormattedError = error.format();
    // Don't write the request row if the sim dataset doesn't exist -- it'll violate the table's foreign key constraint
    if(error.type != ErrorType.NO_SUCH_SIM_DATASET) {
      await writeFailedExpansionRequest(inputs, constraintReqId, formattedError.extensions);
    }
    return res.status(error.statusCode).json(formattedError);
  }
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
