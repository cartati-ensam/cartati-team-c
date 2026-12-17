export const environment = {
  /**
   * true  = every screen runs on realistic mock data (no backend needed, demo mode).
   * false = real calls through the gateway. Endpoints that do not exist yet answer with a
   *         MissingEndpointError (see MISSING-ENDPOINTS.md at the root of the repo).
   */
  useMocks: true,
  /** All frontend calls go through gateway-service (port 8080), never directly to microservices. */
  gatewayBaseUrl: 'http://localhost:8080',
  /** Shown on the profile screen (C-12). */
  appVersion: '1.0.0'
};
