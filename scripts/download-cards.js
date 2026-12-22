// Downloads all 52 card-face images at build time so the APK works fully
// offline (Bluetooth/local play with no internet). Non-fatal: if the
// download fails, the app falls back to online images + drawn rank/suit.
const fs = require('fs');
const path = require('path');
const https = require('https');

function download(url, dest) {
  return new Promise((resolve) => {
    const req = https.get(url, (res) => {
      if (res.statusCode !== 200) { res.resume(); return resolve(false); }
      const out = fs.createWriteStream(dest);
      res.pipe(out);
      out.on('finish', () => out.close(() => resolve(true)));
      out.on('error', () => resolve(false));
    });
    req.on('error', () => resolve(false));
    req.setTimeout(15000, () => { req.destroy(); resolve(false); });
  });
}

async function downloadCards(destDir) {
  fs.mkdirSync(destDir, { recursive: true });
  const jobs = [];
  for (const rank of 'A23456789TJQK') {
    for (const suit of 'SHDC') {
      const file = (rank === 'T' ? '0' + suit : rank + suit) + '.png';
      jobs.push({ url: 'https://deckofcardsapi.com/static/img/' + file, dest: path.join(destDir, file) });
    }
  }
  // small batches + retries: the image host rate-limits parallel bursts
  let ok = 0;
  for (let attempt = 0; attempt < 8; attempt++) {
    if (attempt) await new Promise((r) => setTimeout(r, 3000));
    const missing = jobs.filter((j) => !fs.existsSync(j.dest) || fs.statSync(j.dest).size === 0);
    if (!missing.length) break;
    for (let i = 0; i < missing.length; i += 4) {
      await Promise.all(missing.slice(i, i + 4).map((j) => download(j.url, j.dest)));
    }
  }
  ok = jobs.filter((j) => fs.existsSync(j.dest) && fs.statSync(j.dest).size > 0).length;
  console.log('[download-cards] bundled ' + ok + '/52 card faces');
  return ok;
}

if (require.main === module) {
  downloadCards(process.argv[2] || 'cards').then((ok) => process.exit(ok === 52 ? 0 : 1));
}

module.exports = { downloadCards };
