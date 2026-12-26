import { defineConfig } from '@playwright/test'

export default defineConfig({
  globalSetup: './setup.ts',
  testDir: '.',
  workers: 1,
  retries: 0,
  timeout: 45000,
  reporter: [['list']],
  outputDir: 'results',
  use: {
    baseURL: process.env.DOTBOOK_URL ?? 'http://localhost:8420',
    timezoneId: 'America/New_York',
    locale: 'en-US',
    trace: 'retain-on-failure',
  },
})
