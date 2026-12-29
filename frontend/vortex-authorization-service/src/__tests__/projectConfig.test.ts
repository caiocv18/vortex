// @vitest-environment node
import { describe, expect, it } from 'vitest';
import viteConfig from '../../vite.config';

describe('vite.config.ts build', () => {
  it('drops every console call from the production bundle, and still minifies it', () => {
    expect(viteConfig({ command: 'build', mode: 'production' }).build).toMatchObject({
      rolldownOptions: {
        output: { minify: { compress: { dropConsole: true }, mangle: true, codegen: true } },
      },
    });
  });

  it('keeps the console in the other modes', () => {
    expect(viteConfig({ command: 'build', mode: 'development' }).build).not.toMatchObject({
      rolldownOptions: { output: { minify: { compress: { dropConsole: true } } } },
    });
  });
});
