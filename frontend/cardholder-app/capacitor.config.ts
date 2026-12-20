import type { CapacitorConfig } from '@capacitor/cli';

/**
 * Mobile build of the same Angular code (CFL-80). The native project is not committed:
 * `npx cap add android` creates it locally and in CI (see README, "Mobile (Capacitor)").
 */
const config: CapacitorConfig = {
  appId: 'ma.cartati.bank',
  appName: 'CARTATI Banque',
  webDir: 'dist/cardholder-app/browser',
  server: {
    /*
     * The demo gateway has no TLS (http://…:8080). With the default "https" scheme the
     * WebView would block every call as mixed content, so the app is served from
     * http://localhost, an origin the gateway's CORS already accepts.
     * cleartext lets Android send plain HTTP to the gateway. Demo only: a real
     * deployment puts the gateway behind HTTPS and removes both lines.
     */
    androidScheme: 'http',
    cleartext: true
  }
};

export default config;
