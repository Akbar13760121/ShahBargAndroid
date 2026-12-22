const fs = require('fs');
const path = require('path');

const javaDir = path.join('android', 'app', 'src', 'main', 'java', 'ir', 'shahbarg', 'pasur');
if (!fs.existsSync(path.join('android', 'app'))) {
  console.log('[install-native] android project not generated yet, skipping');
  process.exit(0);
}
fs.mkdirSync(javaDir, { recursive: true });
for (const file of ['LocalServerPlugin.java', 'MainActivity.java']) {
  fs.copyFileSync(path.join('native', file), path.join(javaDir, file));
  console.log('[install-native] copied', file);
}
const gradlePath = path.join('android', 'app', 'build.gradle');
let gradle = fs.readFileSync(gradlePath, 'utf8');
gradle = gradle.replace(/versionCode \d+/, 'versionCode 21');
gradle = gradle.replace(/versionName "[^"]*"/, 'versionName "2.1-local"');
fs.writeFileSync(gradlePath, gradle);
console.log('[install-native] version set to 21 / 2.1-local');
