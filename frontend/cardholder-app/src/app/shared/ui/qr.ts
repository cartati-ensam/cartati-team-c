import qrcode from 'qrcode-generator';

/** QR code as one SVG path (1 unit = 1 module, 2-module quiet zone) for the C-11b payment code. */
export function qrPath(payload: string): { d: string; size: number } {
  const qr = qrcode(0, 'M');
  qr.addData(payload);
  qr.make();
  const n = qr.getModuleCount();
  const q = 2;
  let d = '';
  for (let r = 0; r < n; r++) {
    for (let c = 0; c < n; c++) {
      if (qr.isDark(r, c)) {
        d += `M${c + q} ${r + q}h1v1h-1z`;
      }
    }
  }
  return { d, size: n + 2 * q };
}
