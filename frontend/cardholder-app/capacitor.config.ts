import type { CapacitorConfig } from '@capacitor/cli';

/**
 * Mobile build of the same Angular code. The native projects are not committed:
 * `npx cap add android` creates them locally (see README).
 */
const config: CapacitorConfig = {
  appId: 'ma.cartati.bank',
  appName: 'CARTATI Banque',
  webDir: 'dist/cardholder-app/browser'
};

export default config;
