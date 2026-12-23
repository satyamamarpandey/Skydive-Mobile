// Renders play/en-US/featureGraphic.png (1024x500, no alpha). Run: node tools/feature.cjs
const { chromium } = require('playwright'); const fs = require('fs'); const path = require('path');
const root = path.join(__dirname, '..'); const icon = fs.readFileSync(path.join(root, 'play/en-US/icon.png')).toString('base64');
const chips = ['“open Notes”', '“scroll down”', '“click 3”'];
(async () => {
  const b = await chromium.launch(); const p = await b.newPage({ viewport: { width: 1024, height: 500 } });
  await p.setContent(`<body style="margin:0;width:1024px;height:500px;display:flex;align-items:center;gap:52px;padding-left:76px;box-sizing:border-box;background:radial-gradient(700px 300px at 78% 118%,#1d6fa5 0,transparent 70%),linear-gradient(165deg,#0b1020 0,#141c44 60%,#1e3a8a 100%);font-family:Inter,Roboto,system-ui,sans-serif;color:#fff">
  <img src="data:image/png;base64,${icon}" style="width:226px;height:226px;border-radius:52px;box-shadow:0 18px 50px #0009"><div><div style="font-size:108px;font-weight:700;letter-spacing:-3px;line-height:1">Updraft</div>
  <div style="font-size:34px;margin:18px 0 28px;color:#7fe3f5">Control your phone with your voice.</div><div style="display:flex;gap:14px">${chips.map((c) => `<span style="font-size:23px;padding:9px 20px;border-radius:99px;border:1px solid #ffffff55;background:#ffffff1a">${c}</span>`).join('')}</div></div></body>`);
  await p.screenshot({ path: path.join(root, 'play/en-US/featureGraphic.png') }); await b.close();
})();
