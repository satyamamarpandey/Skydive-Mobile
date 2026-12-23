// Puts a one-line heading above each raw screenshot and writes the upload sizes. Raw screenshots come from
// android/app/src/test/kotlin/dev/updraft/android/ui/StoreScreenshotsTest.kt (see ../README.md).
// Run: NODE_PATH=$(npm root -g) node store/tools/frame.cjs store      (needs the "playwright" package and its Chromium)
// Play's rules used here: phone 9:16 family with the long side at most twice the short side, tablets 9:16 with each
// side at least 1080 px, JPEG or 24-bit PNG without alpha, a heading that takes less than 20% of the picture.
const { chromium } = require('playwright');
const fs = require('fs'), path = require('path');
const root = process.argv[2];
const tablet = {
  '01-apps': 'You choose the apps. Everything starts off.',
  '02-activity': 'A log of what it did, kept on the device',
  '03-workflows': 'Save steps you repeat as workflows',
  '04-settings': 'You decide how often it asks first',
};
const heads = {
  phone: {
    '01-home': 'Control your phone with your voice',
    '02-apps': 'You choose the apps. Everything starts off.',
    '03-app-permissions': 'Set what it may do in each app',
    '04-workflows': 'Save steps you repeat as workflows',
    '05-confirmation': 'It asks before it sends a message',
    '06-activity': 'A log of what it did, kept on the phone',
    '07-languages': '14 languages. Most are still in beta.',
    '08-safety': 'You decide how often it asks first',
  },
  seven: tablet, ten: tablet,
};
const sizes = { phone: [1080, 2160], seven: [1080, 1920], ten: [1440, 2560] };
const outDir = { phone: 'phoneScreenshots', seven: 'sevenInchScreenshots', ten: 'tenInchScreenshots' };
(async () => {
  const b = await chromium.launch();
  for (const d of Object.keys(heads)) for (const [n, text] of Object.entries(heads[d])) {
    const [W, H] = sizes[d];
    const file = path.join(root, 'raw', d, n + '.png');
    const img = fs.readFileSync(file).toString('base64');
    const rw = fs.readFileSync(file).readUInt32BE(16), rh = fs.readFileSync(file).readUInt32BE(20);
    const headH = Math.round(H * 0.115), pad = Math.round(H * 0.025);
    const scale = Math.min((H - headH - pad) / rh, (W * 0.9) / rw);
    const iw = Math.round(rw * scale), ih = Math.round(rh * scale);
    const fs1 = Math.round(W * 0.058);
    const top = Math.max(0, Math.round((H - headH - pad - ih) / 2)); // spare height, shared above and below
    const html = `<html><body style="margin:0;padding-top:${top}px;box-sizing:border-box;width:${W}px;height:${H}px;background:#101418;font-family:Roboto,'Helvetica Neue',Arial,sans-serif;overflow:hidden">
<div style="height:${headH}px;display:flex;align-items:center;justify-content:center;text-align:center;padding:0 ${W * 0.06}px;box-sizing:border-box;color:#E6EBF0;font-size:${fs1}px;font-weight:700;line-height:1.15">${text}</div>
<div style="display:flex;justify-content:center;align-items:flex-start">
<img src="data:image/png;base64,${img}" style="width:${iw}px;height:${ih}px;border-radius:${Math.round(W * 0.03)}px;border:3px solid #9CC9FF;box-sizing:border-box"></div></body></html>`;
    const p = await b.newPage({ viewport: { width: W, height: H } });
    await p.setContent(html);
    const dir = path.join(root, 'play/en-US', outDir[d]);
    fs.mkdirSync(dir, { recursive: true });
    await p.screenshot({ path: path.join(dir, n + '.png'), omitBackground: false });
    await p.close();
  }
  await b.close();
})();
