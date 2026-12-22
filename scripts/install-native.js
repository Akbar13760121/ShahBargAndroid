const fs = require('fs');
const path = require('path');

const javaDir = path.join('android', 'app', 'src', 'main', 'java', 'ir', 'shahbarg', 'pasur');
if (!fs.existsSync(path.join('android', 'app'))) {
  console.log('[install-native] android project not generated yet, skipping');
  process.exit(0);
}
fs.mkdirSync(javaDir, { recursive: true });
for (const file of ['LocalServerPlugin.java', 'BluetoothPlugin.java', 'MainActivity.java']) {
  fs.copyFileSync(path.join('native', file), path.join(javaDir, file));
  console.log('[install-native] copied', file);
}

const manifestPath = path.join('android', 'app', 'src', 'main', 'AndroidManifest.xml');
let manifest = fs.readFileSync(manifestPath, 'utf8');
for (const perm of [
  'android.permission.BLUETOOTH',
  'android.permission.BLUETOOTH_ADMIN',
  'android.permission.BLUETOOTH_CONNECT',
  'android.permission.BLUETOOTH_SCAN',
]) {
  if (!manifest.includes(perm)) {
    manifest = manifest.replace(
      '</manifest>',
      `    <uses-permission android:name="${perm}" />\n</manifest>`
    );
    console.log('[install-native] added permission', perm);
  }
}
fs.writeFileSync(manifestPath, manifest);

const gradlePath = path.join('android', 'app', 'build.gradle');
let gradle = fs.readFileSync(gradlePath, 'utf8');
gradle = gradle.replace(/versionCode \d+/, 'versionCode 43');
gradle = gradle.replace(/versionName "[^"]*"/, 'versionName "2.4-akbar-pasur"');
fs.writeFileSync(gradlePath, gradle);
console.log('[install-native] version set to 31 / 2.4-akbar-pasur');

try {
  const { generateIcons } = require('./generate-icon');
  generateIcons(path.join('android', 'app', 'src', 'main', 'res'));
  console.log('[install-native] launcher icons generated');
} catch (e) {
  console.error('[install-native] icon generation failed', e);
  process.exit(1);
}
