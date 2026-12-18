let pending = 0;
const listeners = new Set<(active: boolean) => void>();

export function watchRequests(listener: (active: boolean) => void): () => void {
  listeners.add(listener);
  listener(pending > 0);
  return () => { listeners.delete(listener); };
}

export function beginRequest(): () => void {
  pending++;
  if (pending === 1) listeners.forEach(listener => listener(true));
  let finished = false;
  return () => {
    if (finished) return;
    finished = true;
    pending--;
    if (pending === 0) listeners.forEach(listener => listener(false));
  };
}
