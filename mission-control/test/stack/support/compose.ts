import { spawnSync } from 'node:child_process';
import { basename, dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

/** The root of this checkout. */
export const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '../../../..');

/** Exists while the broker is down on purpose, until its guard has started it again. Holds the reason when that failed. */
export const brokerMarker = (root = ROOT) => join(root, 'mission-control/test-results/broker-down');

/**
 * The options of `docker compose`: to build from this checkout, and to run the containers of the main checkout.
 *
 * There is one set of containers, and Compose names their project after the folder of the main checkout. A worktree
 * also takes the .env files and mounted folders from there: with its own, Compose would recreate containers
 * that run, and leave them bound to a folder that goes away.
 */
export function composeOptions(root = ROOT): { build: string[]; run: string[] } {
  const git = spawnSync('git', ['rev-parse', '--path-format=absolute', '--git-common-dir', '--git-dir'], { cwd: root, encoding: 'utf8' });
  /** The git directory of the main checkout, and of this one. */
  const [common, own] = git.status === 0 ? git.stdout.trim().split(/\r?\n/) : [];
  const checkout = common ? dirname(common) : root;
  const project = ['-p', basename(checkout).toLowerCase().replace(/[^a-z0-9_-]/g, '').replace(/^[_-]+/, '')];
  return { build: project, run: common === own ? project : [...project, '--project-directory', checkout, '-f', join(root, 'docker-compose.yml')] };
}
