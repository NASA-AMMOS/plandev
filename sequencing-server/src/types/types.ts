export enum DictionaryType {
  COMMAND = 'COMMAND',
  CHANNEL = 'CHANNEL',
  PARAMETER = 'PARAMETER',
}

export type TemplateExpansionInputs = {
  seqIds: string[],
  simulationDatasetId: number,
  requestedBy: string,
  requestReason: string | undefined | null,
  force: boolean
}
