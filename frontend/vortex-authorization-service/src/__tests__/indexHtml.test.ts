// @vitest-environment node
import { existsSync, readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

const projectRoot = fileURLToPath(new URL('../../', import.meta.url));

describe('index.html', () => {
  it('points the icon to a file the site serves', () => {
    const html = readFileSync(path.join(projectRoot, 'index.html'), 'utf8');
    const [, type, href] = /<link rel="icon" type="([^"]+)" href="([^"]+)"/.exec(html)!;

    expect(existsSync(path.join(projectRoot, 'public', href))).toBe(true);
    expect(type).toBe('image/png');
  });
});
