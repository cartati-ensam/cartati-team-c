import { BackendOperation, splitOperationId, toOperation, toOperationPage } from './operation-mapper';

function line(over: Partial<BackendOperation> = {}): BackendOperation {
  return {
    operationId: '0f8e2c1a-1111-4000-8000-000000000001', type: 'AUTHORIZATION',
    transactionId: '0f8e2c1a-1111-4000-8000-000000000001', cardId: 'card-1', maskedPan: '497010******1234',
    status: 'AUTORISEE', refusalCode: null, amountMinor: 45000, currency: 'MAD', merchantId: 'MRC-0001',
    balanceAfterMinor: 955000, occurredAt: '2026-12-10T10:00:00Z', ...over
  };
}

describe('operation-mapper (card-service history, CFL-77)', () => {
  it('maps an accepted payment as money out, with the merchant id as label', () => {
    const op = toOperation(line());
    expect(op.type).toBe('PAIEMENT');
    expect(op.status).toBe('AUTORISEE');
    expect(op.signedMinor).toBe(-45000);
    expect(op.merchantName).toBe('MRC-0001');
    expect(op.id).toBe('0f8e2c1a-1111-4000-8000-000000000001~AUTHORIZATION');
    expect(op.reference).toBe('TX-0F8E2C1A');
  });

  it('moves no money for a refused payment or a reversal', () => {
    expect(toOperation(line({ status: 'REFUSEE', refusalCode: 'SOLDE_INSUFFISANT' })).signedMinor).toBe(0);
    expect(toOperation(line({ type: 'REVERSAL', status: 'ANNULEE' })).type).toBe('ANNULATION');
    expect(toOperation(line({ type: 'REVERSAL', status: 'ANNULEE' })).signedMinor).toBe(0);
  });

  it('shows a top-up as accepted money in', () => {
    const op = toOperation(line({ type: 'TOPUP', status: 'CREDITEE', transactionId: null, merchantId: null }));
    expect(op.type).toBe('RECHARGE');
    expect(op.status).toBe('AUTORISEE');
    expect(op.signedMinor).toBe(45000);
    expect(op.merchantName).toBe('Recharge prépayée');
  });

  it('lists the refunds of a payment, total or partial', () => {
    const op = toOperation(line(), [
      line({ type: 'REFUND', status: 'REMBOURSEE', operationId: 'r1', amountMinor: 10000 }),
      line({ type: 'REVERSAL', status: 'ANNULEE' })
    ]);
    expect(op.refunds?.length).toBe(1);
    expect(op.refunds?.[0].type).toBe('PARTIEL');
  });

  it('reads the backend page shape and splits the app id back', () => {
    const page = toOperationPage({ content: [line()], page: 2, size: 20, totalElements: 41, totalPages: 3 });
    expect(page.number).toBe(2);
    expect(page.content.length).toBe(1);
    expect(splitOperationId('abc~REVERSAL')).toEqual({ operationId: 'abc', type: 'REVERSAL' });
    expect(splitOperationId('abc').type).toBeUndefined();
  });
});
