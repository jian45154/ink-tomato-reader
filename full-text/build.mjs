import { build } from 'esbuild';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const directory = dirname(fileURLToPath(import.meta.url));
await build({
  absWorkingDir: directory,
  entryPoints: ['runtime.mjs'],
  inject: [resolve(directory, 'buffer.mjs')],
  alias: {
    'node:buffer': 'buffer/',
    'node:crypto': resolve(directory, 'platform.mjs'),
    'node:zlib': resolve(directory, 'platform.mjs'),
    'node:fs/promises': resolve(directory, 'platform.mjs'),
    'node:path': resolve(directory, 'platform.mjs')
  },
  bundle: true,
  platform: 'browser',
  format: 'iife',
  target: 'chrome67',
  outfile: resolve(process.argv[2])
});
