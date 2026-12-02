/**
 * SPEC-M030 step 5: extra steps for phone makers whose battery savers stop background work even when the app is
 * left out of battery optimisation. Menu names differ between versions, so the steps say what to look for.
 * Q-M1: Ayan's phone is a OnePlus Nord CE 4 on Android 16 (OxygenOS).
 */
export interface BatteryGuide {
  maker: string;
  steps: string[];
}

const COLOR_OS_STEPS = [
  'Open App info → Battery usage (or Battery) and turn on "Allow background activity".',
  'In the same place, turn on "Allow auto launch" (on some versions: Settings → Apps → Auto launch).',
  'Open recent apps and lock Hishaab (tap its menu → Lock) so cleaning recent apps does not stop it.',
];

const GUIDES: { match: RegExp; guide: BatteryGuide }[] = [
  { match: /^oneplus$/i, guide: { maker: 'OnePlus', steps: COLOR_OS_STEPS } },
  { match: /^(oppo|realme)$/i, guide: { maker: 'OPPO / realme', steps: COLOR_OS_STEPS } },
  {
    match: /^(xiaomi|redmi|poco)$/i,
    guide: {
      maker: 'Xiaomi',
      steps: ['Open App info and turn on "Autostart".', 'App info → Battery saver → choose "No restrictions".'],
    },
  },
  {
    match: /^samsung$/i,
    guide: {
      maker: 'Samsung',
      steps: ['Open App info → Battery and choose "Unrestricted".', 'Settings → Battery → Background usage limits: make sure Hishaab is not in "Sleeping apps".'],
    },
  },
  {
    match: /^(vivo|iqoo)$/i,
    guide: { maker: 'vivo', steps: ['Open App info → Battery → turn on "Allow high background power consumption".', 'Settings → Apps → Autostart: turn on Hishaab.'] },
  },
];

export function batteryGuide(manufacturer: string): BatteryGuide | null {
  const m = manufacturer.trim();
  return GUIDES.find((g) => g.match.test(m))?.guide ?? null;
}
