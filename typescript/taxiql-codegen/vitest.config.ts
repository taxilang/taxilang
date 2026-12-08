import { defineConfig } from 'vitest/config';

export default defineConfig({
  test: {
    // Tests change the working directory, which worker threads can't do
    pool: 'forks',
  },
});
