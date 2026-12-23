export enum DictionaryType {
  COMMAND = 'COMMAND',
  CHANNEL = 'CHANNEL',
  PARAMETER = 'PARAMETER',
}

export type SimulationDataset = {
  id: number,
  model_id: number,
  status: string,
  canceled: boolean,
  simulation_specification: {
    sim_spec_id: number,
    plan_id: number
  }
};

export type ConstraintRequest = {
  id: number,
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
};

export type Constraint = {
  constraint_invocation_id: number,
  constraint_id: number,
  constraint_revision: number,
  arguments: object,
  constraint_metadata: {
    latest_version: [
      { revision: number }
    ]
  }
};

export type TemplateExpansionInputs = {
  seqIds: string[],
  simulationDatasetId: number,
  requestedBy: string,
  requestReason: string | undefined | null,
  force: boolean
}
