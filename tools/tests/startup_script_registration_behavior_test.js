'use strict';

// Exercise the actual MainActivity registration methods against a recording WebView provider.
// No Android framework is needed, and a regression in the production methods reaches this test.
const fs = require('fs');
const path = require('path');
const os = require('os');
const cp = require('child_process');
const args = process.argv.slice(2);
const option = (name, fallback) => args.includes(name) ? args[args.indexOf(name) + 1] : fallback;
const repo = path.resolve(__dirname, '../..');
const out = path.resolve(option('--out', fs.mkdtempSync(path.join(os.tmpdir(), 'median-startup-scripts-'))));
const jdk = option('--jdk', process.env.JAVA_HOME || '');
const executable = name => jdk ? path.join(jdk, 'bin', name + (process.platform === 'win32' ? '.exe' : '')) : name;
const activity = require('./source_view').viewText();
// Access modifiers may be private or protected depending on whether the method
// was moved into a superclass or a controller that the Activity delegates to.
const findMethod = signature => {
  const plain = activity.indexOf(signature);
  if (plain >= 0) return plain;
  const alt = signature.replace('    private ', '    protected ');
  const swapped = alt === signature ? signature.replace('    protected ', '    private ') : alt;
  return activity.indexOf(swapped);
};
// 方法体按花括号配平截取。搬进 UserScriptController 后各方法不再相邻，
// 整段 slice 会把无关方法一起拖进来，因此逐个方法取。
const sliceMethod = signature => {
  const start = findMethod(signature);
  if (start < 0) throw new Error('Production method was not found: ' + signature);
  const open = activity.indexOf('{', start);
  let depth = 0;
  for (let i = open; i < activity.length; i++) {
    if (activity[i] === '{') depth++;
    else if (activity[i] === '}') {
      depth--;
      if (depth === 0) return activity.slice(start, i + 1);
    }
  }
  throw new Error('Unbalanced method body: ' + signature);
};
const methods = [
  '    private void installPreparedDocumentStartUserScripts(WebView target) {',
  '    private void installDocumentStartUserScripts(WebView target) {',
  '    private void installDocumentStartUserScripts(WebView target, String token,',
  '    private void removeDocumentStartUserScripts(WebView target) {',
].map(sliceMethod).join('\n');
const fields = ['startupScriptToken', 'startupScriptPayloads', 'startupScriptPayloadsApplied',
  'startupDataReady', 'startupReady', 'webView', 'scriptStore'];
const declarations = fields.map(name => {
  const line = activity.split(/\r?\n/).find(line => new RegExp('^    (?:private|protected) (?:final )?[^;=]+\\b' + name + '(?: =|;)').test(line));
  if (!line) throw new Error('Production field was not found: ' + name);
  return line;
}).join('\n');
fs.mkdirSync(out, { recursive: true });
const harness = path.join(out, 'StartupScriptRegistrationHarness.java');
fs.writeFileSync(harness, `package com.xinyv.median;
import java.util.*;
import java.util.concurrent.*;
final class BrowserCore {
${declarations}
 final Map<WebView, String> scriptBridgeTokens = new HashMap<WebView, String>();
 final Map<WebView, List<ScriptHandler>> scriptHandlers = new HashMap<WebView, List<ScriptHandler>>();
 final Set<WebView> documentStartScriptViews = new HashSet<WebView>();
}
final class StartupScriptRegistrationHarness {
 private final BrowserCore core = new BrowserCore();
 private void cancelScriptRequests(WebView target) {}
${methods}
 void dataReady(boolean enabled) {
  core.scriptStore = new UserScriptStore(enabled);
  core.startupScriptToken = enabled ? "prepared-0123456789abcdef0123456789abcdef" : "";
  core.startupScriptPayloads = enabled ? Collections.singletonList(new UserScriptStore.DocumentStartPayload("prepared-source")) : Collections.<UserScriptStore.DocumentStartPayload>emptyList();
  core.startupDataReady = true;
  installPreparedDocumentStartUserScripts(core.webView);
 }
 WebView configureFirst() {
  WebView target = new WebView();
  installDocumentStartUserScripts(target);
  core.webView = target;
  return target;
 }
 void complete() {
  core.startupReady = true;
  if (core.startupDataReady) installPreparedDocumentStartUserScripts(core.webView);
 }
 void repeatPrepared() { installPreparedDocumentStartUserScripts(core.webView); }
 WebView newTab() { WebView target = new WebView(); installDocumentStartUserScripts(target); return target; }
 String token(WebView view) { return core.scriptBridgeTokens.get(view); }
 String retainedToken() { return core.startupScriptToken; }
 int retainedPayloads() { return core.startupScriptPayloads.size(); }
 int builds() { return core.scriptStore.builds; }
 boolean registered(WebView view) { return core.documentStartScriptViews.contains(view); }
}
final class WebView { int adds, removes, active; }
interface ScriptHandler { void remove(); }
final class WebViewFeature {
 static final String DOCUMENT_START_SCRIPT = "DOCUMENT_START_SCRIPT";
 static boolean supported = true;
 static boolean isFeatureSupported(String feature) { return supported; }
}
final class WebViewCompat {
 static ScriptHandler addDocumentStartJavaScript(final WebView target, String source, Set<String> origins) {
  target.adds++; target.active++;
  return new ScriptHandler() {
   private boolean removed;
   public void remove() { if (!removed) { removed = true; target.removes++; target.active--; } }
  };
 }
}
final class UrlCleaner {
 static int sequence;
 static String randomToken() { return "fresh-0123456789abcdef0123456789abcdef-" + (++sequence); }
}
final class UserScriptStore {
 final boolean enabled;
 int builds;
 UserScriptStore(boolean enabled) { this.enabled = enabled; }
 boolean hasEnabledScripts() { return enabled; }
 List<DocumentStartPayload> buildDocumentStartPayloads(String token) {
  builds++; return Collections.singletonList(new DocumentStartPayload("built-source-" + token));
 }
 static final class DocumentStartPayload {
  final String source;
  final Set<String> allowedOriginRules = Collections.singleton("*");
  DocumentStartPayload(String source) { this.source = source; }
 }
}
`);
function run(command, arguments_) {
  const result = cp.spawnSync(command, arguments_, { encoding: 'utf8', windowsHide: true });
  if (result.error) throw result.error;
  if (result.status !== 0) throw new Error(result.stdout + result.stderr);
  if (result.stdout) process.stdout.write(result.stdout);
}
run(executable('javac'), ['-encoding', 'UTF-8', '--release', '17', '-d', out,
  harness, path.join(__dirname, 'StartupScriptRegistrationSelfTest.java')]);
run(executable('java'), ['-cp', out, 'com.xinyv.median.StartupScriptRegistrationSelfTest']);
