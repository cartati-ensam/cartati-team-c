/**
 * Production build (Vercel): `ng build` swaps environment.ts for this file (angular.json fileReplacements).
 * Same shape as environment.ts; only the values differ.
 */
export const environment = {
  /** The deployed site always talks to the real backend. */
  useMocks: false,
  /** The public gateway on the VPS (Caddy + HTTPS in front of gateway-service). */
  gatewayBaseUrl: 'https://159-173-84-247.sslip.io',
  /** Shown on the profile screen (C-12). */
  appVersion: '1.0.0'
};
