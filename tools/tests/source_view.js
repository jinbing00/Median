'use strict';
// Logical source view shared by test harnesses and static checks.
//
// Why: production methods are being moved out of MainActivity into same-package
// controllers. The behavior tests extract methods verbatim by signature from the
// production source, so they must read one logical view that contains both the
// Activity and every controller that received its methods. Without this, a method
// move would silently break the tests or, worse, make them test a stale copy.
//
// Contract:
//  - MainActivity.java is always FIRST. Intra-file order assertions in
//    static_checks.sh depend on its original layout, so its prefix is unchanged.
//  - EXTRACTED lists classes that received methods moved out of MainActivity.
//    Append to it whenever a new class is split out; no harness needs editing.
//  - An explicit override path (--source/--main for baseline comparison) bypasses
//    the view and reads exactly the requested file.

const fs = require('node:fs');
const path = require('node:path');

const repo = path.resolve(__dirname, '../..');
const javaDir = process.env.MEDIAN_SOURCE_JAVA_DIR ||
  path.join(repo, 'app/src/main/java/com/xinyv/median');

// Order: MainActivity first, then extracted classes in a stable (alphabetical) order.
const EXTRACTED = [
  'BackupController.java',
  'BrowserChromeController.java',
  'BrowserCore.java',
  'DownloadController.java',
  'DownloadToolkit.java',
  'ExternalNavigationController.java',
  'HomeCustomizationController.java',
  'HomeSearchOverlayController.java',
  'LibrarySheetController.java',
  'InputCoordinator.java',
  'MediaSnifferController.java',
  'MenuSheetController.java',
  'NavigationRequestController.java',
  'PageToolsController.java',
  'QrScannerController.java',
  'SiteSettingsController.java',
  'AdPickerController.java',
  'NavigationCoordinator.java',
  'ProtectionController.java',
  'SheetContentController.java',
  'TabController.java',
  'UserScriptController.java',
  'WebViewSetupController.java',
  'AppearanceController.java',
  'SettingsPanelController.java',
  'PermissionController.java',
  'StartupController.java',
];

function viewText() {
  return ['MainActivity.java', ...EXTRACTED].map(name => {
    const full = path.join(javaDir, name);
    return fs.existsSync(full) ? fs.readFileSync(full, 'utf8') : '';
  }).join('\n');
}

// Override is only used for frozen-baseline comparisons; production always uses the view.
function reviewSource(overridePath) {
  if (overridePath) return fs.readFileSync(path.resolve(overridePath), 'utf8');
  return viewText();
}

// Every harness extracts production methods by exact signature. A method that moved into a
// superclass or a controller may be protected or package-private, so try all three forms.
function findSignature(haystack, signature) {
  for (const form of [signature, signature.replace('    private ', '    protected '),
                      signature.replace('    private ', '    ')]) {
    const i = haystack.indexOf(form);
    if (i >= 0) return i;
  }
  return -1;
}

module.exports = { repo, javaDir, EXTRACTED, viewText, reviewSource, findSignature };

// CLI: write the logical view to a file (used by static_checks.sh) or stdout.
if (require.main === module) {
  const out = process.argv[2];
  const text = viewText();
  if (out) fs.writeFileSync(path.resolve(out), text);
  else process.stdout.write(text);
}
