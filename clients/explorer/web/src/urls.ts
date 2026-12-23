// What the back end serves next to its calls.

/** A step's picture: from the history, or from the saved map of that name. */
export const pictureUrl = (mapName: string, evidenceId?: string) =>
  evidenceId && `${mapName ? `/maps/${encodeURIComponent(mapName)}` : ""}/pictures/${encodeURIComponent(evidenceId)}`;
export const fileUrl = (mapName: string) => `/maps/${encodeURIComponent(mapName)}/file`;
