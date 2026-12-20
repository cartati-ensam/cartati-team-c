/**
 * Android build (CFL-80): `npm run build:mobile` swaps environment.ts for this file.
 * Same shape as environment.ts; only the values differ.
 */
export const environment = {
  /** The mobile app always talks to the real backend: login and balance must work on the phone. */
  useMocks: false,
  /**
   * The gateway as seen from the phone, never "localhost" (that is the phone itself).
   * 10.0.2.2 = the PC running docker compose, seen from the Android emulator.
   * On a real phone on the same Wi-Fi, put the PC's IP instead (e.g. http://192.168.1.20:8080)
   * and rebuild.
   */
  gatewayBaseUrl: 'http://10.0.2.2:8080',
  /** Shown on the profile screen (C-12). */
  appVersion: '1.0.0'
};
