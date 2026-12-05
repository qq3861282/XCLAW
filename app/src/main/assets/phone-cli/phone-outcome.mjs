/** A planner's turn budget is a checkpoint; authentication/spend/API failures remain blockers. */
export function classifyOutcome(result, code, signal, continuous) {
  const checkpoint = continuous && !signal && result?.subtype === 'error_max_turns';
  return { checkpoint, failed: !checkpoint && (code !== 0 || !result || !!result.is_error) };
}
