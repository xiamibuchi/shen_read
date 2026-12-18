export function createProgressWake(canRefresh: () => boolean, refresh: () => Promise<unknown>) {
  let running = false; let requested = false;
  return async () => {
    requested = true;
    if (running) return;
    running = true;
    try {
      while (requested && canRefresh()) {
        requested = false;
        await refresh();
      }
    } finally { running = false; }
  };
}

export function shouldPollProgress(online: boolean, visible: boolean, live: boolean) {
  return online && visible && !live;
}
