import { Provider } from '@angular/core';
import { environment } from '../../environments/environment';
import { AdminApi, HttpAdminApi, MockAdminApi } from './admin/admin.api';
import { AgentApi, HttpAgentApi, MockAgentApi } from './agent/agent.api';
import { AuthApi, HttpAuthApi, MockAuthApi } from './auth/auth.api';
import { ClientApi, HttpClientApi, MockClientApi } from './client/client.api';

/**
 * One switch for the whole app: environment.useMocks.
 * Screens only inject the abstract classes (AuthApi, ClientApi, AgentApi, AdminApi).
 */
export function provideData(useMocks = environment.useMocks): Provider[] {
  return useMocks
    ? [
        { provide: AuthApi, useClass: MockAuthApi },
        { provide: ClientApi, useClass: MockClientApi },
        { provide: AgentApi, useClass: MockAgentApi },
        { provide: AdminApi, useClass: MockAdminApi }
      ]
    : [
        { provide: AuthApi, useClass: HttpAuthApi },
        { provide: ClientApi, useClass: HttpClientApi },
        { provide: AgentApi, useClass: HttpAgentApi },
        { provide: AdminApi, useClass: HttpAdminApi }
      ];
}
