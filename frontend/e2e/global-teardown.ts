import fs from 'node:fs';
import { STATE_FILE, readRunState } from './support/env.ts';
import { teardownRunFixtures } from './support/db-helper.ts';

export default async function globalTeardown(): Promise<void> {
  if (!fs.existsSync(STATE_FILE)) {
    return;
  }
  try {
    const state = readRunState();
    teardownRunFixtures(state);
  } finally {
    if (fs.existsSync(STATE_FILE)) {
      fs.rmSync(STATE_FILE, { force: true });
    }
  }
}
