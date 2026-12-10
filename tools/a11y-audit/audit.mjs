// Accessibility audit of both websites in a real browser.
//
// Runs axe-core (WCAG 2.1 A/AA + best practices) on 7 screens, logged out and logged in, and checks
// that a job can be chosen with the keyboard alone. Unlike the unit tests (jsdom), a real browser
// can measure colour contrast and whole-page structure.
//
//   cd tools/a11y-audit && npm install && npm run audit
//
// Needs the stack running (docker compose up -d) and Edge or Chrome installed (BROWSER=chrome).
// Logins come only from the environment, never from this file (no credentials in code):
//   CANDIDATE_EMAIL, CANDIDATE_PASSWORD, RECRUITER_EMAIL, RECRUITER_PASSWORD
// Exits with 1 if any rule is broken or a job cannot be reached by keyboard.
import { chromium } from 'playwright-core';
import { AxeBuilder } from '@axe-core/playwright';

const PORTAL = process.env.PORTAL_URL || 'http://localhost:5173';
const DASHBOARD = process.env.DASHBOARD_URL || 'http://localhost:4200';
const CHANNEL = process.env.BROWSER === 'chrome' ? 'chrome' : 'msedge';
const missing = ['CANDIDATE_EMAIL', 'CANDIDATE_PASSWORD', 'RECRUITER_EMAIL', 'RECRUITER_PASSWORD']
  .filter((name) => !process.env[name]);
if (missing.length) {
  console.error(`Set ${missing.join(', ')} first: the audit logs in as a candidate and a recruiter.`);
  process.exit(2);
}
const CANDIDATE = [process.env.CANDIDATE_EMAIL, process.env.CANDIDATE_PASSWORD];
const RECRUITER = [process.env.RECRUITER_EMAIL, process.env.RECRUITER_PASSWORD];
const TAGS = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'best-practice'];

let problems = 0;

async function audit(page, name) {
  await page.waitForTimeout(800);
  const { violations } = await new AxeBuilder({ page }).withTags(TAGS).analyze();
  problems += violations.length;
  console.log(`${violations.length ? 'FAIL' : 'ok  '} ${name}: ${violations.length} rule(s) broken`);
  for (const v of violations) {
    console.log(`     [${v.impact}] ${v.id}: ${v.help} (${v.nodes.length}x)`);
    for (const n of v.nodes.slice(0, 3)) console.log(`       ${n.target.join(' ')}`);
  }
}

/** Keyboard only: Tab until a job button has focus, press Enter, check it got selected. */
async function keyboardChoosesAJob(page, name, presses = 40) {
  await page.locator('body').click({ position: { x: 1, y: 1 } });
  for (let i = 1; i <= presses; i++) {
    await page.keyboard.press('Tab');
    if (await page.evaluate(() => document.activeElement?.classList.contains('job-select'))) {
      await page.keyboard.press('Enter');
      await page.waitForTimeout(800);
      // The portal moves focus to the apply form after a choice, so check the pressed job button itself.
      const pressed = await page.evaluate(() => document.querySelector('.job-select[aria-pressed="true"]') ? 'true' : 'false');
      const ok = pressed === 'true';
      if (!ok) problems++;
      console.log(`${ok ? 'ok  ' : 'FAIL'} ${name}: keyboard reaches a job after ${i} Tab(s), Enter selects it`);
      return;
    }
  }
  problems++;
  console.log(`FAIL ${name}: no job reachable with ${presses} Tabs`);
}

const browser = await chromium.launch({ channel: CHANNEL, headless: true });
try {
  let ctx = await browser.newContext({ viewport: { width: 1280, height: 900 } });
  let page = await ctx.newPage();
  await page.goto(PORTAL, { waitUntil: 'networkidle' });
  await audit(page, 'Portal: logged out');
  await page.getByRole('button', { name: 'Create an account' }).click();
  await audit(page, 'Portal: sign-up form');
  await page.getByRole('button', { name: 'Log in' }).last().click();
  await page.getByLabel('Email').fill(CANDIDATE[0]);
  await page.getByLabel('Password', { exact: true }).fill(CANDIDATE[1]);
  await page.getByRole('button', { name: 'Log in' }).first().click();
  await page.waitForLoadState('networkidle');
  await audit(page, 'Portal: candidate logged in');
  await keyboardChoosesAJob(page, 'Portal');
  await audit(page, 'Portal: job selected (apply form)');
  await ctx.close();

  ctx = await browser.newContext({ viewport: { width: 1280, height: 900 } });
  page = await ctx.newPage();
  await page.goto(DASHBOARD, { waitUntil: 'networkidle' });
  await audit(page, 'Dashboard: login page');
  await page.getByLabel('Email').fill(RECRUITER[0]);
  await page.getByLabel('Password', { exact: true }).fill(RECRUITER[1]);
  await page.getByRole('button', { name: 'Log in' }).click();
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(1500);
  await audit(page, 'Dashboard: logged in');
  await keyboardChoosesAJob(page, 'Dashboard');
  const ai = page.getByRole('button', { name: /AI analysis/i }).first();
  if (await ai.count()) {
    await ai.click();
    await page.waitForTimeout(1500);
    await audit(page, 'Dashboard: AI analysis open');
  }
  await ctx.close();
} finally {
  await browser.close();
}
console.log(problems ? `\n${problems} problem(s) found.` : '\nNo accessibility problems found.');
process.exit(problems ? 1 : 0);
