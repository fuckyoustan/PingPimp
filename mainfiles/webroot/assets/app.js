"use strict";
/* PingPimp WebUI: a remote for the PingPimp daemon. Every setting goes through
   its CLI; the page never changes the system by itself. Needs the global Vue. */
const { createApp, reactive, ref, computed, watch, onMounted, nextTick } = Vue;

const MODDIR = '/data/adb/modules/PingPimp';
const BIN = MODDIR + '/system/bin/PingPimp';

/* ---------- root bridge (KernelSU / APatch / MMRL compatible) ---------- */
let serial = 0;
function run(command) {
  return new Promise((resolve) => {
    if (!window.ksu) return resolve({ code: 1, out: '', err: 'Root bridge unavailable' });
    const name = 'pp_cb_' + Date.now() + '_' + serial++;
    window[name] = (code, out, err) => { delete window[name]; resolve({ code, out: (out || '').trim(), err }); };
    try { window.ksu.exec(command, '{}', name); }
    catch (e) { delete window[name]; resolve({ code: 1, out: '', err: String(e) }); }
  });
}
async function exec(command) {
  const r = await run(command);
  if (r.code !== 0) throw new Error(r.err || 'exit ' + r.code);
  return r.out;
}
const quote = (s) => "'" + String(s).replaceAll("'", "'\\''") + "'";
const pp = (...args) => exec([BIN, ...args.map(quote)].join(' '));
function toast(message) {
  if (window.ksu && window.ksu.toast) window.ksu.toast(String(message));
}
function lsGet(key) { try { return localStorage.getItem(key); } catch (e) { return null; } }
function lsSet(key, val) { try { localStorage.setItem(key, val); } catch (e) { /* storage blocked */ } }

async function openExternalLink(uri, event) {
  if (event) event.preventDefault();
  try { await exec('am start -a android.intent.action.VIEW -d ' + quote(uri)); }
  catch (e) { toast(e.message); }
}

const defaultMessages = [
  "Blaming lag? Sounds like a massive skill issue tbh.",
  "Ping so low I'm literally predicting the future.",
  "My connection is officially more stable than my mental health.",
  "They think I'm scripting. Nah, just PingPimp doing its thing.",
  "Imagine lagging in 2026. Couldn't be me.",
  "I'd tell you to touch grass, but your ping is too high to render it.",
  "PingPimp on, brain off, still carrying this team.",
  "If only PingPimp could optimize my life choices...",
  "My ping is lower than my GPA right now. We take those.",
  "Powered by PingPimp. Your excuses are officially invalid.",
  "Lag? Sorry, I don't speak 'McDonalds Wi-Fi'.",
  "Running on pure caffeine and 0% packet loss.",
  "Enemies crying in all-chat is my favorite background music.",
  "Smooth connection, chaotic gameplay. Perfectly balanced.",
  "PingPimp: Turning script kiddies into absolute gods since day one."
];
const DNS_PROVIDERS = [
  { value: '360', text: '360 Secure DNS' },
  { value: 'adguard', text: 'AdGuard' },
  { value: 'adguard-family', text: 'AdGuard Family' },
  { value: 'adguard-unfiltered', text: 'AdGuard Unfiltered' },
  { value: 'aha-chicago', text: 'AhaDNS Chicago' },
  { value: 'aha-india', text: 'AhaDNS India' },
  { value: 'aha-italy', text: 'AhaDNS Italy' },
  { value: 'aha-losangeles', text: 'AhaDNS Los Angeles' },
  { value: 'aha-netherlands', text: 'AhaDNS Netherlands' },
  { value: 'aha-newyork', text: 'AhaDNS New York' },
  { value: 'aha-norway', text: 'AhaDNS Norway' },
  { value: 'aha-poland', text: 'AhaDNS Poland' },
  { value: 'aha-spain', text: 'AhaDNS Spain' },
  { value: 'ali', text: 'AliDNS' },
  { value: 'applied-privacy', text: 'Applied Privacy DNS' },
  { value: 'arapurayil', text: 'Arapurayil DNS' },
  { value: 'bitgeek', text: 'BitGeek DNS' },
  { value: 'bitwiseshift', text: 'BitwiseShift DNS' },
  { value: 'blah-finland', text: 'Blah DNS Finland' },
  { value: 'blah-germany', text: 'Blah DNS Germany' },
  { value: 'blah-japan', text: 'Blah DNS Japan' },
  { value: 'censurfridns-anycast', text: 'UncensoredDNS Anycast' },
  { value: 'censurfridns-unicast', text: 'UncensoredDNS Unicast' },
  { value: 'cfiec', text: 'CFIEC Public DNS' },
  { value: 'cira-private', text: 'CIRA Private' },
  { value: 'cira-protected', text: 'CIRA Protected' },
  { value: 'cleanbrowsing', text: 'CleanBrowsing' },
  { value: 'cleanbrowsing-adult', text: 'CleanBrowsing Adult' },
  { value: 'cleanbrowsing-family', text: 'CleanBrowsing Family' },
  { value: 'cleanbrowsing-security', text: 'CleanBrowsing Security' },
  { value: 'cloudflare-family', text: 'Cloudflare Family' },
  { value: 'cloudflare-security', text: 'Cloudflare Security' },
  { value: 'cloudflare-standard', text: 'Cloudflare Standard' },
  { value: 'cmrg', text: 'CMRG DNS' },
  { value: 'comss-east', text: 'Comss East DNS' },
  { value: 'comss-west', text: 'Comss West DNS' },
  { value: 'controld-ads', text: 'ControlD Block Ads' },
  { value: 'controld-malware', text: 'ControlD Block Malware' },
  { value: 'controld-nonfiltering', text: 'ControlD Non-filtering' },
  { value: 'controld-social', text: 'ControlD Block Social' },
  { value: 'cznic', text: 'CZ.NIC ODVR' },
  { value: 'dandelionsprout', text: 'Dandelion Sprout DNS' },
  { value: 'decloudus', text: 'DeCloudUs DNS' },
  { value: 'digitale-gesellschaft', text: 'Digitale Gesellschaft DNS' },
  { value: 'dnsforfamily', text: 'DNS For Family' },
  { value: 'dnsforge', text: 'DNS Forge' },
  { value: 'dnslify', text: 'DNSlify DNS' },
  { value: 'dnspod', text: 'DNSPod Public DNS+' },
  { value: 'dnsprivacy1', text: 'DNS Privacy AT 1' },
  { value: 'dnsprivacy2', text: 'DNS Privacy AT 2' },
  { value: 'ffmuc', text: 'FFMUC DNS' },
  { value: 'future', text: 'Future DNS' },
  { value: 'getdnsapi', text: 'Stubby DNS (getdnsapi.net)' },
  { value: 'go6lab', text: 'Go6Lab DNS' },
  { value: 'google', text: 'Google DNS' },
  { value: 'ibksturm', text: 'ibksturm DNS' },
  { value: 'iij', text: 'IIJ DNS' },
  { value: 'larsdebruin', text: 'Lars de Bruin DNS' },
  { value: 'lelux', text: 'Lelux DNS' },
  { value: 'libredns', text: 'LibreDNS' },
  { value: 'mullvad-adblock', text: 'Mullvad Ad Blocking' },
  { value: 'mullvad-nonfiltering', text: 'Mullvad Non-filtering' },
  { value: 'nextdns', text: 'NextDNS' },
  { value: 'nextdns-anycast', text: 'NextDNS Anycast' },
  { value: 'neutopia', text: 'Neutopia DNS' },
  { value: 'niccl', text: 'NIC CL DNS' },
  { value: 'oarc', text: 'OARC DNS' },
  { value: 'OpenBLD', text: 'OpenBLD DNS' },
  { value: 'opendns', text: 'OpenDNS' },
  { value: 'oszx', text: 'OSZX DNS' },
  { value: 'privacy-japan', text: 'TiarapDNS Japan' },
  { value: 'privacy-singapore', text: 'TiarapDNS Singapore' },
  { value: 'pumplex', text: 'PumpleX DNS' },
  { value: 'quad9-ecs', text: 'Quad9 ECS' },
  { value: 'quad9-standard', text: 'Quad9 Standard' },
  { value: 'quad9-unsecured', text: 'Quad9 Unsecured' },
  { value: 'redfish', text: 'Redfish DNS' },
  { value: 'restena', text: 'Fondation Restena DNS' },
  { value: 'rethink-nonfiltering', text: 'RethinkDNS Non-filtering' },
  { value: 'seby', text: 'SebyDNS' },
  { value: 'securedns', text: 'SecureDNS EU' },
  { value: 'sinodun', text: 'dnsovertls.sinodun.com' },
  { value: 'sinodun1', text: 'dnsovertls1.sinodun.com' },
  { value: 'snopyta', text: 'Snopyta DNS' },
  { value: 'switch', text: 'Switch DNS' }
];

const dnsMap = {
  'default': '', 'custom': '',
  'cloudflare-standard': 'one.one.one.one',
  'cloudflare-family': 'family.cloudflare-dns.com',
  'cloudflare-security': 'security.cloudflare-dns.com',
  'google': 'dns.google',
  'quad9-standard': 'dns.quad9.net',
  'quad9-unsecured': 'dns10.quad9.net',
  'quad9-ecs': 'dns11.quad9.net',
  'cleanbrowsing': 'doh.cleanbrowsing.org',
  'cleanbrowsing-family': 'family-filter-dns.cleanbrowsing.org',
  'cleanbrowsing-adult': 'adult-filter-dns.cleanbrowsing.org',
  'cleanbrowsing-security': 'security-filter-dns.cleanbrowsing.org',
  'nextdns': 'dns.nextdns.io',
  'nextdns-anycast': 'anycast.dns.nextdns.io',
  'adguard': 'dns.adguard-dns.com',
  'adguard-family': 'family.adguard-dns.com',
  'adguard-unfiltered': 'unfiltered.adguard-dns.com',
  'opendns': 'dns.opendns.com',
  'redfish': 'dns.rubyfish.cn',
  'switch': 'dns.switch.ch',
  'future': 'dns.futuredns.me',
  'comss-west': 'dns.comss.one',
  'comss-east': 'dns.east.comss.one',
  'cira-private': 'family.canadianshield.cira.ca',
  'cira-protected': 'protected.canadianshield.cira.ca',
  'blah-finland': 'dot-fi.blahdns.com',
  'blah-japan': 'dot-jp.blahdns.com',
  'blah-germany': 'dot-de.blahdns.com',
  'snopyta': 'fi.dot.dns.snopyta.org',
  'dnsforfamily': 'dns-dot.dnsforfamily.com',
  'cznic': 'odvr.nic.cz',
  'ali': 'dns.alidns.com',
  'cfiec': 'dns.cfiec.net',
  '360': 'dot.360.cn',
  'iij': 'public.dns.iij.jp',
  'dnspod': 'dot.pub',
  'privacy-singapore': 'dot.tiarap.org',
  'privacy-japan': 'jp.tiar.app',
  'oszx': 'dns.oszx.co',
  'pumplex': 'dns.pumplex.com',
  'applied-privacy': 'dot1.applied-privacy.net',
  'decloudus': 'dns.decloudus.com',
  'lelux': 'resolver-eu.lelux.fi',
  'dnsforge': 'dnsforge.de',
  'restena': 'kaitain.restena.lu',
  'ffmuc': 'dot.ffmuc.net',
  'digitale-gesellschaft': 'dns.digitale-gesellschaft.ch',
  'libredns': 'dot.libredns.gr',
  'ibksturm': 'ibksturm.synology.me',
  'getdnsapi': 'getdnsapi.net',
  'sinodun': 'dnsovertls.sinodun.com',
  'sinodun1': 'dnsovertls1.sinodun.com',
  'censurfridns-unicast': 'unicast.censurfridns.dk',
  'censurfridns-anycast': 'anycast.censurfridns.dk',
  'cmrg': 'dns.cmrg.net',
  'larsdebruin': 'dns.larsdebruin.net',
  'bitwiseshift': 'dns-tls.bitwiseshift.net',
  'dnsprivacy1': 'ns1.dnsprivacy.at',
  'dnsprivacy2': 'ns2.dnsprivacy.at',
  'bitgeek': 'dns.bitgeek.in',
  'neutopia': 'dns.neutopia.org',
  'go6lab': 'privacydns.go6lab.si',
  'securedns': 'dot.securedns.eu',
  'niccl': 'dnsotls.lab.nic.cl',
  'oarc': 'tls-dns-u.odvr.dns-oarc.net',
  'aha-netherlands': 'dot.nl.ahadns.net',
  'aha-india': 'dot.in.ahadns.net',
  'aha-losangeles': 'dot.la.ahadns.net',
  'aha-newyork': 'dot.ny.ahadns.net',
  'aha-poland': 'dot.pl.ahadns.net',
  'aha-italy': 'dot.it.ahadns.net',
  'aha-spain': 'dot.es.ahadns.net',
  'aha-norway': 'dot.no.ahadns.net',
  'aha-chicago': 'dot.chi.ahadns.net',
  'seby': 'dot.seby.io',
  'dnslify': 'doh.dnslify.com',
  'rethink-nonfiltering': 'max.rethinkdns.com',
  'controld-nonfiltering': 'p0.freedns.controld.com',
  'controld-malware': 'p1.freedns.controld.com',
  'controld-ads': 'p2.freedns.controld.com',
  'controld-social': 'p3.freedns.controld.com',
  'mullvad-nonfiltering': 'doh.mullvad.net',
  'mullvad-adblock': 'adblock.doh.mullvad.net',
  'arapurayil': 'dns.arapurayil.com',
  'OpenBLD': 'ric.openbld.net',
  'dandelionsprout': 'dandelionsprout.asuscomm.com'
};
/* Only providers with a known hostname can be applied. */
const PROVIDERS = DNS_PROVIDERS.filter((p) => dnsMap[p.value])
  .sort((a, b) => a.text.localeCompare(b.text, undefined, { sensitivity: 'base' }));
const providerOf = (host) => {
  if (!host || host === 'default') return 'default';
  const known = PROVIDERS.find((p) => dnsMap[p.value] === host);
  return known ? known.value : 'custom';
};

const PRESETS = [
  ['default', 'presetDefault', 'Default'], ['game', 'presetGame', 'Game'],
  ['download', 'presetDownload', 'Download'], ['streaming', 'presetStreaming', 'Streaming'],
  ['social', 'presetSocialMedia', 'Social Media'], ['browsing', 'presetBrowsing', 'Browsing'],
  ['outdoor', 'presetOutdoor', 'Outdoor'],
];
const IPV6_MODES = [
  ['system', 'ipv6System', 'System'], ['optimize', 'ipv6Optimize', 'Optimize'], ['disable', 'ipv6Disable', 'Disable'],
];

/* ---------- state ---------- */
const S = reactive({
  activeTab: 'home',
  lang: 'en',
  tr: {},
  monetOn: true,
  floatingNav: false,
  navHidden: false,
  device: { ver: '-', model: '-', android: '-', kernel: '-', chipset: '-' },
  banner: { url: 'assets/a.gif', message: '' },
  loaded: false,
  error: '',
  cfg: {},          // the daemon's config, as `status` prints it
  st: {},           // live status
  running: false,
  paused: false,
  algos: [],
  log: [],
  ipv6: { running: false, result: null },
  apps: { started: false, loading: true, error: false, user: [], system: [] },
  langDialog: false,
  info: { open: false, icon: '', title: '', desc: '' },
  picker: { open: false, title: '', options: [], value: '' },
});

const pickerCb = { fn: null };
function openPicker(title, options, value, cb) {
  Object.assign(S.picker, { title: title || '', options: options || [], value, open: true });
  pickerCb.fn = cb;
}

function t(key, fallback) {
  const v = S.tr[key];
  if (v !== undefined && v !== null && v !== '') return v;
  return fallback !== undefined ? fallback : '';
}

/* ---------- daemon ---------- */
const isOn = (key) => S.cfg[key] === '1';
const listOf = (key) => (S.cfg[key] || '').split(',').filter(Boolean);

/* Writes run one after another so two quick taps cannot overtake each other,
   and a status read started before a write never overwrites it. */
let chain = Promise.resolve();
let writes = 0;
let pending = 0;

async function refresh() {
  const seen = writes;
  let out;
  try { out = await pp('status'); }
  catch (e) { S.error = e.message; return; }
  if (seen !== writes || pending) return;
  const cfg = {};
  const st = {};
  for (const line of out.split('\n')) {
    const i = line.indexOf('=');
    if (i < 0) continue;
    const key = line.slice(0, i);
    const value = line.slice(i + 1);
    if (key === 'running') S.running = value === '1';
    else if (key === 'paused') S.paused = value === '1';
    else if (key.startsWith('cfg.')) cfg[key.slice(4)] = value;
    else if (key.startsWith('st.')) st[key.slice(3)] = value;
  }
  S.cfg = cfg;
  S.st = st;
  S.loaded = true;
  S.error = '';
}

function command(...args) {
  writes++;
  pending++;
  chain = chain.then(async () => {
    try { await pp(...args); S.error = ''; }
    catch (e) { toast(e.message); S.error = e.message; }
    finally { pending--; }
    if (!pending) { await refresh(); await loadLog(); }
  });
  return chain;
}

function set(key, value) {
  S.cfg[key] = value;
  return command('set', key, value);
}

async function loadLog() {
  try {
    const out = await pp('log');
    S.log = out.split('\n').filter(Boolean).slice(-60).reverse().map((line) => {
      const [time, status, ...rest] = line.split('|');
      return { time: new Date(time * 1000).toLocaleTimeString(), status, message: rest.join('|') };
    });
  } catch (e) { /* the status read already reports a broken daemon */ }
}

async function saveLog() {
  try {
    await exec('cp /data/adb/pingpimp/log.txt /sdcard/PingPimp.log');
    toast(t('toastLogSaved', 'Log saved to /sdcard/PingPimp.log'));
  } catch (e) { toast(e.message); }
}

async function restoreAll() {
  if (!window.confirm(t('confirmRestore', 'Restore every original value and turn all tweaks off?'))) return;
  await command('restore');
}

/* ---------- IPv6 check (read-only) ---------- */
function parseIpv6Check(out) {
  const result = { kernel: '', addresses: [], gateway: '', ping: null };
  for (const line of out.split('\n')) {
    const [tag, first, ...rest] = line.trim().split(' ');
    if (tag === 'KERNEL') result.kernel = first;
    else if (tag === 'ADDR' && first !== 'none' && rest.length) result.addresses.push({ ip: first, iface: rest.join(' ') });
    else if (tag === 'GW' && first !== 'none') result.gateway = first;
    else if (tag === 'PING' && /^\d+$/.test(first) && rest.length) result.ping = { ms: first, target: rest.join(' ') };
  }
  return result;
}

async function runIpv6Check() {
  if (S.ipv6.running) return;
  S.ipv6.running = true;
  try { S.ipv6.result = parseIpv6Check(await pp('ipv6check')); }
  catch (e) { S.ipv6.result = parseIpv6Check(''); toast(e.message); }
  finally { S.ipv6.running = false; }
}

/* Fills the app's %1$s / %2$d placeholders. */
const fill = (text, ...values) => text.replace(/%(\d)\$[sd]/g, (_, n) => values[n - 1]);

/* [status, text] per fact; a missing kernel or engine ends the list there. */
function ipv6Lines(r) {
  const say = (key, fallback, ...values) => fill(t(key, fallback), ...values);
  if (r.kernel === 'missing') return [['fail', say('ipv6_check_kernel_missing', 'Kernel: no IPv6 compiled in')]];
  if (r.kernel !== 'ok' && r.kernel !== 'disabled') return [['fail', say('ipv6_check_native_fail', 'Native engine unavailable')]];
  const lines = [r.kernel === 'ok'
    ? ['ok', say('ipv6_check_kernel_ok', 'Kernel: IPv6 supported and active')]
    : ['warn', say('ipv6_check_kernel_disabled', 'Kernel: supported but currently disabled')]];
  if (!r.addresses.length) lines.push(['fail', say('ipv6_check_addr_none', 'No public IPv6 address (IPv4 or link-local only)')]);
  for (const a of r.addresses) lines.push(['ok', say('ipv6_check_addr', 'Public IPv6: %1$s (%2$s)', a.ip, a.iface)]);
  lines.push(r.gateway
    ? ['ok', say('ipv6_check_gw', 'Default gateway: %1$s', r.gateway)]
    : ['fail', say('ipv6_check_gw_none', 'No IPv6 default route')]);
  lines.push(r.ping
    ? ['ok', say('ipv6_check_ping', 'IPv6 internet: %1$d ms via %2$s', r.ping.ms, r.ping.target)]
    : ['fail', say('ipv6_check_ping_none', 'IPv6 internet unreachable (timeout)')]);
  return lines;
}

function ipv6Verdict(r) {
  if (r.ping) return fill(t('ipv6_check_ready', 'IPv6 up and reachable, %1$d ms'), r.ping.ms);
  const [key, fallback] = r.kernel === 'missing' ? ['ipv6_check_unsupported', 'This kernel has no IPv6']
    : r.kernel === 'disabled' ? ['ipv6_check_disabled', 'IPv6 is disabled on this device']
    : r.kernel === 'ok' ? ['ipv6_check_down', 'IPv6 present but not reachable']
    : ['ipv6_check_native_fail', 'Native engine unavailable'];
  return t(key, fallback);
}

/* ---------- device ---------- */
async function updateDeviceInfo() {
  const read = async (key, cmd) => {
    try { S.device[key] = (await exec(cmd)) || '-'; } catch (e) { /* keep '-' */ }
  };
  await Promise.all([
    read('ver', "sed -n 's/^version=//p' " + MODDIR + '/module.prop'),
    read('kernel', 'uname -r'),
    read('model', 'getprop ro.product.model'),
    read('android', 'getprop ro.build.version.release'),
    read('chipset', 'getprop ro.board.platform'),
  ]);
}

/* ---------- appearance, kept in the module directory ---------- */
const UI_SETTINGS = MODDIR + '/webui.conf';

async function loadUiSettings() {
  try {
    const out = await exec('cat ' + UI_SETTINGS + ' 2>/dev/null');
    return Object.fromEntries(out.split('\n').filter((l) => l.includes('=')).map((l) => l.split('=')));
  } catch (e) { return {}; }
}

let persistTimer = null;
function persistUiSettings() {
  clearTimeout(persistTimer);
  persistTimer = setTimeout(() => {
    const lines = ['monet=' + (S.monetOn ? 'on' : 'off'), 'nav=' + (S.floatingNav ? 'floating' : 'bar'), 'lang=' + S.lang];
    run("printf '%s\\n' " + lines.map(quote).join(' ') + ' > ' + UI_SETTINGS);
  }, 120);
}

async function loadLanguage(lang) {
  try {
    const response = await fetch('assets/lang/' + lang + '.json');
    if (!response.ok) throw new Error('missing language file');
    S.tr = await response.json();
    S.lang = lang;
    lsSet('pingpimp_lang', lang);
    document.documentElement.setAttribute('dir', lang === 'ar' ? 'rtl' : 'ltr');
    document.documentElement.setAttribute('lang', lang);
    persistUiSettings();
    rotateBannerMessage();
  } catch (e) {
    if (lang !== 'en') await loadLanguage('en');
  }
}

function applyMonet(on) {
  S.monetOn = !!on;
  document.documentElement.setAttribute('data-monet', on ? 'on' : 'off');
  lsSet('pingpimp_monet', on ? 'on' : 'off');
}

function applyNav(floating) {
  S.floatingNav = !!floating;
  S.navHidden = false;
  document.documentElement.setAttribute('data-nav', floating ? 'floating' : 'bar');
  lsSet('pingpimp_nav', floating ? 'floating' : 'bar');
}

/* ---------- banner ---------- */
const BANNER_ASSETS = MODDIR + '/webroot/assets';
const BANNER_CONFIG = MODDIR + '/banner.txt';
const BANNER_EXTS = ['gif', 'jpg', 'jpeg', 'png', 'webp'];
const BANNER_MAX_BYTES = 5 * 1024 * 1024;
const removeCustomBanners = () => exec('rm -f ' + BANNER_EXTS.map((e) => BANNER_ASSETS + '/custom_banner.' + e).join(' '));

async function setBannerSrc() {
  const name = (await run('cat ' + BANNER_CONFIG + ' 2>/dev/null')).out;
  const known = BANNER_EXTS.some((e) => name === 'custom_banner.' + e);
  S.banner.url = known ? 'assets/' + name + '?t=' + Date.now() : 'assets/a.gif';
}

async function uploadBannerFile(file) {
  const ext = (file.name.split('.').pop() || '').toLowerCase();
  if (!BANNER_EXTS.includes(ext) || !file.size || file.size > BANNER_MAX_BYTES) {
    toast(t('toastBannerBad', 'Use a GIF, JPG, PNG or WebP image up to 5 MB.'));
    return;
  }
  const staged = MODDIR + '/.banner_b64';
  try {
    const data = await new Promise((resolve, reject) => {
      const reader = new FileReader();
      reader.onload = () => resolve(reader.result.slice(reader.result.indexOf(',') + 1));
      reader.onerror = () => reject(reader.error);
      reader.readAsDataURL(file);
    });
    await exec(': > ' + staged);
    for (let i = 0; i < data.length; i += 60000) {
      await exec('printf %s ' + quote(data.slice(i, i + 60000)) + ' >> ' + staged);
    }
    await removeCustomBanners();
    await exec('base64 -d ' + staged + ' > ' + BANNER_ASSETS + '/custom_banner.' + ext);
    await exec('echo custom_banner.' + ext + ' > ' + BANNER_CONFIG);
    await setBannerSrc();
  } catch (e) { toast(e.message); }
  finally { run('rm -f ' + staged); }
}

async function resetBanner() {
  try {
    await removeCustomBanners();
    await exec('echo default > ' + BANNER_CONFIG);
    await setBannerSrc();
  } catch (e) { toast(e.message); }
}

function rotateBannerMessage() {
  const messages = S.tr.bannerMessages || defaultMessages;
  S.banner.message = messages[Math.floor(Math.random() * messages.length)];
}

/* ---------- apps ---------- */
function labelsFor(names) {
  const labels = {};
  if (!window.ksu || !window.ksu.getPackagesInfo) return labels;
  for (let i = 0; i < names.length; i += 50) {
    try {
      let info = window.ksu.getPackagesInfo(JSON.stringify(names.slice(i, i + 50)));
      if (typeof info === 'string') info = JSON.parse(info);
      for (const app of info) labels[app.packageName] = app.appLabel || app.label || app.appName;
    } catch (e) { /* package names are shown instead */ }
  }
  return labels;
}

async function loadApps() {
  if (S.apps.started) return;
  S.apps.started = true;
  S.apps.loading = true;
  S.apps.error = false;
  try {
    const parse = (out) => out.split('\n').map((l) => l.replace('package:', '').trim()).filter(Boolean);
    const user = new Set(parse(await exec('pm list packages -3')));
    const all = parse(await exec('pm list packages'));
    const labels = labelsFor(all);
    const entries = all.map((packageName) => ({ packageName, appLabel: labels[packageName] || packageName }));
    S.apps.user = entries.filter((a) => user.has(a.packageName));
    S.apps.system = entries.filter((a) => !user.has(a.packageName));
  } catch (e) {
    S.apps.error = true;
    S.apps.started = false;
  } finally {
    S.apps.loading = false;
  }
}

function toggleApp(type, pkg, checked) {
  const key = type === 'isolate' ? 'isolated' : 'boosted';
  const next = new Set(listOf(key));
  if (checked) next.add(pkg.packageName); else next.delete(pkg.packageName);
  set(key, Array.from(next).join(','));
}

/* ---------- components ---------- */
const MATERIAL_ICON_MAP = { bottom_navigation: 'menu', network_node: 'layers' };
const iconLigature = (name) => MATERIAL_ICON_MAP[name] || name;
const PPIcon = {
  props: { name: { type: String, required: true } },
  computed: { ligature() { return iconLigature(this.name); } },
  template: '<span class="pp-icon"><span class="material-symbols-outlined">{{ ligature }}</span></span>'
};
const SwitchCtl = {
  props: {
    modelValue: { type: Boolean, default: false },
    disabled: { type: Boolean, default: false }
  },
  emits: ['update:modelValue'],
  template: [
    '<label class="pp-switch">',
    '  <input type="checkbox" :checked="modelValue" :disabled="disabled"',
    '    @change="$emit(\'update:modelValue\', $event.target.checked)">',
    '  <span class="pp-switch-slider"></span>',
    '</label>'
  ].join('\n')
};
const OptionRow = {
  props: {
    icon: { type: String, default: '' },
    title: { type: String, default: '' },
    desc: { type: String, default: '' },
    ext: { type: String, default: '' },
    disabled: { type: Boolean, default: false },
    clickable: { type: Boolean, default: false }
  },
  emits: ['info', 'click'],
  methods: {
    onText() {
      if (this.clickable) this.$emit('click');
      else if (this.ext) this.$emit('info', { icon: this.icon, title: this.title, desc: this.ext });
    }
  },
  template: [
    '<div class="pp-option"',
    "  :class=\"{ 'disabled-by-auto': disabled, 'pp-option-clickable': clickable }\"",
    '  @click="clickable && $emit(\'click\')">',
    '  <span v-if="icon" class="pp-option-icon"><pp-icon :name="icon"></pp-icon></span>',
    '  <div class="pp-option-text" @click.stop="onText">',
    '    <div class="pp-option-title">{{ title }}</div>',
    '    <div v-if="desc" class="pp-option-desc">{{ desc }}</div>',
    '  </div>',
    '  <slot></slot>',
    '</div>'
  ].join('\n')
};
const SelectCtl = {
  props: {
    modelValue: { type: String, default: '' },
    options: { type: Array, default: () => [] },
    disabled: { type: Boolean, default: false },
    title: { type: String, default: '' }
  },
  emits: ['update:modelValue', 'change'],
  computed: {
    label() {
      const o = this.options.find(o => o.value === this.modelValue);
      return o ? o.text : '';
    }
  },
  methods: {
    open() {
      if (this.disabled) return;
      openPicker(this.title, this.options, this.modelValue, (v, text) => {
        this.$emit('update:modelValue', v);
        this.$emit('change', v, text);
      });
    }
  },
  template: [
    '<div class="pp-option-control">',
    '  <button type="button" class="pp-select-value" :disabled="disabled" @click="open">',
    '    <span class="pp-select-value-text">{{ label }}</span>',
    '    <pp-icon name="expand_more"></pp-icon>',
    '  </button>',
    '</div>'
  ].join('\n')
};
const SourceToggle = {
  props: { modelValue: { type: String, default: 'user' } },
  emits: ['update:modelValue'],
  setup() {
    const opts = [
      { id: 'user', icon: 'apps', labelKey: 'btnUserApps' },
      { id: 'system', icon: 'memory', labelKey: 'btnSystemApps' }
    ];
    return { opts };
  },
  template: [
    '<div class="pp-segment" role="group" aria-label="App source filter">',
    '  <button v-for="opt in opts" :key="opt.id" type="button" class="pp-segment-btn"',
    "    :class=\"{ active: modelValue === opt.id }\"",
    '    :aria-pressed="String(modelValue === opt.id)"',
    '    @click="$emit(\'update:modelValue\', opt.id)">',
    '    <span class="pp-seg-slot">',
    '      <span class="pp-seg-check"><pp-icon name="check"></pp-icon></span>',
    '      <span class="pp-seg-ic"><pp-icon :name="opt.icon"></pp-icon></span>',
    '    </span>',
    '    <span class="pp-seg-label">{{ $t(opt.labelKey) }}</span>',
    '  </button>',
    '</div>'
  ].join('\n')
};

const HomeTab = {
  setup() {
    const rows = computed(() => [
      { icon: 'stars', label: t('devInfoVer', 'PingPimp Version'), value: S.device.ver, primary: true },
      { icon: 'android', label: t('devInfoAndroid', 'Android Version'), value: S.device.android },
      { icon: 'memory', label: t('devInfoKernel', 'Kernel'), value: S.device.kernel },
      { icon: 'laptop_mac', label: t('devInfoChipset', 'Chipset'), value: S.device.chipset },
    ]);
    const online = computed(() => S.st.online === '1');
    const daemon = computed(() => {
      if (!S.loaded) return '…';
      if (S.paused) return t('daemonPaused', 'Paused');
      return S.running ? t('daemonRunning', 'Running') : t('daemonStopped', 'Stopped');
    });
    const openGithub = (e) => openExternalLink('https://github.com/fuckyoustan', e);
    const openTelegram = (e) => openExternalLink('tg://resolve?domain=EverythingAboutArchive', e);
    return { S, rows, online, daemon, openGithub, openTelegram };
  },
  template: `
<div>
  <div class="banner">
    <img :src="S.banner.url" alt="" />
    <div class="banner-message">{{ S.banner.message }}</div>
  </div>

  <div v-if="S.error" class="notice notice-error" role="alert">
    <pp-icon name="error"></pp-icon><span>{{ S.error }}</span>
  </div>

  <div class="stat-row">
    <div class="stat-card stat-scallop">
      <span class="stat-badge"><pp-icon name="network_check"></pp-icon></span>
      <div class="stat-label">{{ $t('statConnection', 'Connection') }}</div>
      <div class="stat-value" :class="{ bad: S.loaded && !online }">
        {{ online ? $t('statOnline', 'Online') : $t('statOffline', 'Offline') }}
      </div>
      <div class="stat-sub">{{ online ? S.st.score + '/100 · ' + S.st.rtt + ' ms' : '-' }}</div>
    </div>
    <div class="stat-card stat-clover">
      <span class="stat-badge"><pp-icon name="bolt"></pp-icon></span>
      <div class="stat-label">{{ $t('statDaemon', 'Daemon') }}</div>
      <div class="stat-value" :class="{ bad: S.loaded && !S.running }">{{ daemon }}</div>
      <div class="stat-sub">{{ S.cfg.auto === '1' ? 'Auto: ' + (S.st.activity || '…') : (S.cfg.preset || '-') }}</div>
    </div>
  </div>

  <div class="device-info" role="group">
    <div class="device-info-item identity">
      <div class="label">
        <pp-icon name="smartphone"></pp-icon>
        <span>{{ $t('devInfoModel', 'Device Model') }}</span>
      </div>
      <div class="value">{{ S.device.model }}</div>
    </div>
    <div v-for="row in rows" :key="row.icon" class="device-info-item" :class="{ 'is-primary': row.primary }">
      <div class="label"><pp-icon :name="row.icon"></pp-icon><span>{{ row.label }}</span></div>
      <div class="value">{{ row.value }}</div>
    </div>
  </div>

  <div class="dev-card">
    <div class="dev-profile">
      <img src="assets/profil.png" alt="" class="dev-avatar" />
      <div class="dev-info">
        <div class="dev-username">@fuckyoustan</div>
        <div class="dev-desc">{{ $t('devDesc', 'The Script Kiddie') }}</div>
      </div>
    </div>
    <div class="dev-links">
      <a href="#" class="pp-btn" @click="openGithub"><pp-icon name="code"></pp-icon><span>{{ $t('btnGithub', 'GitHub') }}</span></a>
      <a href="#" class="pp-btn" @click="openTelegram"><pp-icon name="send"></pp-icon><span>{{ $t('btnTelegram', 'Telegram') }}</span></a>
    </div>
  </div>

  <div class="home-footer">{{ $t('footerText', 'created by @fuckyoustan with \\u2764\\uFE0F') }}</div>
</div>`,
};

const AppListTab = {
  props: {
    type: { type: String, required: true },
    icon: { type: String, default: 'shield' },
    titleKey: { type: String, default: '' },
    descKey: { type: String, default: '' },
    placeholderKey: { type: String, default: '' },
  },
  setup(props) {
    const view = ref('user');
    const q = ref('');
    const active = computed(() => new Set(listOf(props.type === 'isolate' ? 'isolated' : 'boosted')));
    const rows = computed(() => {
      const needle = q.value.toLowerCase().trim();
      const act = active.value;
      return (view.value === 'user' ? S.apps.user : S.apps.system)
        .filter((a) => a.appLabel.toLowerCase().includes(needle) || a.packageName.toLowerCase().includes(needle))
        .sort((a, b) => (act.has(b.packageName) - act.has(a.packageName)) || a.appLabel.localeCompare(b.appLabel));
    });
    const isActive = (pkg) => active.value.has(pkg.packageName);
    const stateText = computed(() => {
      if (S.apps.loading) return t('loadingApps', 'Loading apps, please wait...');
      if (S.apps.error) return t('appsFailed', 'Failed to load apps.');
      return t('noAppsFound', 'No apps found');
    });
    const onToggle = (pkg, checked) => toggleApp(props.type, pkg, checked);
    return { S, view, q, rows, isActive, stateText, onToggle };
  },
  template: `
<div>
  <div class="tab-header">
    <div class="tab-header-icon"><pp-icon :name="icon"></pp-icon></div>
    <div class="tab-header-text"><h2>{{ $t(titleKey) }}</h2><p>{{ $t(descKey) }}</p></div>
  </div>
  <div class="pp-search">
    <pp-icon name="search"></pp-icon>
    <input type="text" v-model="q" :placeholder="$t(placeholderKey)" />
  </div>
  <source-toggle v-model="view"></source-toggle>
  <transition-group v-if="rows.length" name="pp-apps" tag="div" class="pp-card">
    <div v-for="pkg in rows" :key="pkg.packageName" class="app-item" :class="{ 'app-item-active': isActive(pkg) }">
      <div class="app-item-leading">
        <img v-if="!pkg.noIcon" class="app-icon" loading="lazy" :src="'ksu://icon/' + pkg.packageName" @error="pkg.noIcon = true" alt="" />
        <div v-else class="app-icon-placeholder"><pp-icon name="android"></pp-icon></div>
        <div class="app-item-text">
          <div class="app-item-label">{{ pkg.appLabel }}</div>
          <div class="app-item-pkg">{{ pkg.packageName }}</div>
        </div>
      </div>
      <switch-ctl :model-value="isActive(pkg)" @update:model-value="v => onToggle(pkg, v)"></switch-ctl>
    </div>
  </transition-group>
  <div v-else class="list-state" :class="{ 'list-error': S.apps.error }">{{ stateText }}</div>
</div>`,
};

/* A DNS choice: provider list plus a free hostname field for "Custom". */
const DnsRow = {
  props: {
    name: { type: String, required: true },
    icon: { type: String, required: true },
    title: { type: String, default: '' },
    desc: { type: String, default: '' },
    ext: { type: String, default: '' },
  },
  emits: ['info'],
  setup(props) {
    const custom = ref(false);
    const input = ref('');
    const value = computed(() => (custom.value ? 'custom' : providerOf(S.cfg[props.name])));
    const options = computed(() => [
      { value: 'default', text: t('dnsDefault', 'Default') },
      { value: 'custom', text: t('dnsCustom', 'Custom DNS') },
      ...PROVIDERS,
    ]);
    watch(() => providerOf(S.cfg[props.name]), (p) => {
      if (p === 'custom') input.value = S.cfg[props.name];
    }, { immediate: true });
    const pick = (next) => {
      custom.value = next === 'custom';
      if (next === 'custom') return;
      set(props.name, next === 'default' ? 'default' : dnsMap[next]);
    };
    const apply = () => {
      const host = input.value.trim();
      if (!host) return toast(t('toastDnsEmpty', 'DNS address cannot be empty.'));
      set(props.name, host).then(() => { custom.value = false; });
    };
    return { value, options, input, pick, apply };
  },
  template: `
<option-row :data-opt="name" :icon="icon" :title="title" :desc="desc" :ext="ext" @info="i => $emit('info', i)">
  <select-ctl :model-value="value" :options="options" :title="title" @change="pick"></select-ctl>
</option-row>
<div v-if="value === 'custom'" class="pp-inline-field" :data-field="name">
  <div class="pp-field-label">{{ $t('customDnsLabel', 'Enter Custom DNS Provider') }}</div>
  <div class="pp-field-row">
    <input type="text" v-model="input" class="pp-input" :placeholder="$t('customDnsPlaceholder', 'e.g. dns.adguard-dns.com')" />
    <button type="button" class="pp-btn pp-btn-filled" @click="apply">{{ $t('btnSet', 'Set') }}</button>
  </div>
</div>`,
};

/* A daemon on/off setting. */
const SettingRow = {
  props: {
    name: { type: String, required: true },
    cfg: { type: String, required: true },
    icon: { type: String, required: true },
    title: { type: String, default: '' },
    desc: { type: String, default: '' },
    ext: { type: String, default: '' },
  },
  emits: ['info'],
  setup(props) {
    const on = computed(() => isOn(props.cfg));
    const toggle = (v) => set(props.cfg, v ? '1' : '0');
    return { on, toggle };
  },
  template: `
<option-row :data-opt="name" :icon="icon" :title="title" :desc="desc" :ext="ext" @info="i => $emit('info', i)">
  <switch-ctl :model-value="on" @update:model-value="toggle"></switch-ctl>
</option-row>`,
};

const ConfigTab = {
  setup() {
    const auto = computed(() => isOn('auto'));
    const presetOptions = computed(() => PRESETS.map(([value, key, text]) => ({ value, text: t(key, text) })));
    const ipv6Options = computed(() => IPV6_MODES.map(([value, key, text]) => ({ value, text: t(key, text) })));
    const tcpOptions = computed(() => [
      { value: '', text: t('tcpDefault', 'Kernel default') },
      ...S.algos.map((a) => ({ value: a, text: a })),
    ]);
    const onInfo = (info) => { S.info = { open: true, icon: info.icon, title: info.title, desc: info.desc }; };
    const checkText = computed(() => {
      if (S.ipv6.running) return t('ipv6_check_running', 'Checking IPv6…');
      return S.ipv6.result ? ipv6Verdict(S.ipv6.result)
        : t('ipv6_check_desc', 'Kernel, public address, gateway and connectivity in one scan.');
    });
    const checkLines = computed(() => (S.ipv6.result ? ipv6Lines(S.ipv6.result) : []));
    const checkIcons = { ok: 'check', warn: 'info', fail: 'close' };
    return { S, auto, presetOptions, ipv6Options, tcpOptions, set, onInfo, runIpv6Check, checkText, checkLines, checkIcons };
  },
  template: `
<div>
  <div class="pp-section-title">{{ $t('tabConfigTitle0', 'AI Automation') }}</div>
  <div class="pp-card">
    <setting-row name="auto" cfg="auto" icon="smart_toy" :title="$t('optAutoMode', 'Smart Auto Mode')"
      :desc="$t('tabConfigDesc0')" :ext="$t('optAutoModeExt')" @info="onInfo"></setting-row>
    <setting-row v-if="auto" name="notify" cfg="notify" icon="notifications" :title="$t('optNotify', 'Auto mode notification')"
      :desc="$t('optNotifyDesc', 'Shows which profile Smart Auto is using.')" :ext="$t('optNotifyExt')" @info="onInfo"></setting-row>
  </div>

  <template v-if="auto">
    <div class="pp-section-title">{{ $t('secAutoDns', 'DNS per network') }}</div>
    <div class="pp-card">
      <dns-row name="dns_mobile" icon="signal_cellular_alt" :title="$t('optAutoDnsMobile', 'Data DNS')"
        :desc="$t('optAutoDnsMobileDesc')" :ext="$t('optAutoDnsMobileExt')" @info="onInfo"></dns-row>
      <dns-row name="dns_wifi" icon="wifi" :title="$t('optAutoDnsWifi', 'WiFi DNS')"
        :desc="$t('optAutoDnsWifiDesc')" :ext="$t('optAutoDnsWifiExt')" @info="onInfo"></dns-row>
    </div>
  </template>

  <template v-else>
    <div class="pp-section-title">{{ $t('tabConfigTitle1', 'Network Tweak') }}</div>
    <div class="pp-card">
      <option-row data-opt="preset" icon="network_node" :title="$t('optPreset', 'Preset Tweak')"
        :desc="$t('tabConfigDesc1')" :ext="$t('optPresetExt')" @info="onInfo">
        <select-ctl :model-value="S.cfg.preset || 'default'" :options="presetOptions"
          :title="$t('optPreset', 'Preset Tweak')" @change="v => set('preset', v)"></select-ctl>
      </option-row>
      <option-row data-opt="tcp" icon="memory" :title="$t('optTcp', 'TCP Algorithm')"
        :desc="$t('optTcpDesc')" :ext="$t('optTcpExt')" @info="onInfo">
        <select-ctl :model-value="S.cfg.tcp || ''" :options="tcpOptions"
          :title="$t('optTcp', 'TCP Algorithm')" @change="v => set('tcp', v)"></select-ctl>
      </option-row>
      <dns-row name="dns_manual" icon="dns" :title="$t('optDns', 'DNS Option')"
        :desc="$t('tabConfigDesc2')" :ext="$t('optDnsExt')" @info="onInfo"></dns-row>
    </div>
  </template>

  <div class="pp-section-title">{{ $t('secIpv6', 'IPv6') }}</div>
  <div class="pp-card">
    <option-row data-opt="ipv6check" clickable icon="language" :title="$t('ipv6_check', 'IPv6 check')"
      :desc="checkText" @click="runIpv6Check">
      <span v-if="S.ipv6.running" class="pp-spinner" role="progressbar"></span>
      <pp-icon v-else name="search" class="option-arrow"></pp-icon>
    </option-row>
    <div v-for="([status, text], i) in checkLines" :key="i" class="check-line" :class="'check-' + status">
      <pp-icon :name="checkIcons[status]"></pp-icon><span>{{ text }}</span>
    </div>
    <option-row data-opt="ipv6" icon="vpn_lock" :title="$t('optIpv6Mode', 'IPv6 mode')"
      :desc="$t('optIpv6ModeDesc', 'Leave as is, optimize, or turn IPv6 off.')" :ext="$t('optIpv6ModeExt')" @info="onInfo">
      <select-ctl :model-value="S.cfg.ipv6 || 'system'" :options="ipv6Options"
        :title="$t('optIpv6Mode', 'IPv6 mode')" @change="v => set('ipv6', v)"></select-ctl>
    </option-row>
  </div>

  <div class="pp-section-title">{{ $t('tabConfigTitle3', 'Optimize Internet') }}</div>
  <div class="pp-card">
    <setting-row name="netstate" cfg="t_net_state" icon="wifi_find" :title="$t('optNetState', 'Disable Network State')"
      :desc="$t('tabConfigDesc3')" :ext="$t('optNetStateExt')" @info="onInfo"></setting-row>
    <setting-row name="wifips" cfg="t_wifips" icon="wifi_tethering" :title="$t('optWifiPs', 'WiFi Low Jitter')"
      :desc="$t('optWifiPsDesc')" :ext="$t('optWifiPsExt')" @info="onInfo"></setting-row>
    <setting-row name="conntrack" cfg="t_conntrack" icon="lan" :title="$t('optConntrack', 'ConnTrack Optimization')"
      :desc="$t('optConntrackDesc')" :ext="$t('optConntrackExt')" @info="onInfo"></setting-row>
    <setting-row name="saver" cfg="t_saver" icon="data_saver_on" :title="$t('optDataSaver', 'Enable Data Saver')"
      :desc="$t('tabConfigDesc5')" :ext="$t('optDataSaverExt')" @info="onInfo"></setting-row>
  </div>

  <div class="pp-section-title">{{ $t('tabConfigTitle6', 'Advanced Tweaks') }}</div>
  <div class="pp-card">
    <setting-row name="nic" cfg="t_nic" icon="settings_ethernet" :title="$t('optNic', 'NIC Offloading')"
      :desc="$t('tabConfigDesc6')" :ext="$t('optNicExt')" @info="onInfo"></setting-row>
    <setting-row name="irq" cfg="t_irq" icon="developer_board" :title="$t('optIrq', 'Hardware IRQ Affinity')"
      :desc="$t('tabConfigDesc7')" :ext="$t('optIrqExt')" @info="onInfo"></setting-row>
    <setting-row name="ksoft" cfg="t_ksoft" icon="bolt" :title="$t('optKsoft', 'Ksoftirqd Boost')"
      :desc="$t('tabConfigDesc9')" :ext="$t('optKsoftExt')" @info="onInfo"></setting-row>
    <setting-row name="tc" cfg="t_tc" icon="speed" :title="$t('optTc', 'Traffic control')"
      :desc="$t('optTcDesc', 'Queues packets so games stay responsive under load.')" :ext="$t('optTcExt')" @info="onInfo"></setting-row>
  </div>
</div>`,
};

const SettingsTab = {
  setup() {
    const fileInput = ref(null);
    const pickBanner = () => { if (fileInput.value) fileInput.value.click(); };
    const onBannerFile = (e) => {
      const file = e.target.files && e.target.files[0];
      e.target.value = '';
      if (file) uploadBannerFile(file);
    };
    const onInfo = (info) => { S.info = { open: true, icon: info.icon, title: info.title, desc: info.desc }; };
    const monet = (v) => { applyMonet(v); persistUiSettings(); };
    const nav = (v) => { applyNav(v); persistUiSettings(); };
    const apply = () => command('apply');
    return { S, fileInput, pickBanner, onBannerFile, onInfo, monet, nav, apply, restoreAll, saveLog, resetBanner };
  },
  template: `
<div>
  <div class="pp-section-title">{{ $t('secDaemon', 'Daemon') }}</div>
  <div class="pp-card">
    <setting-row name="boot_apply" cfg="boot_apply" icon="restart_alt" :title="$t('optBootApply', 'Apply on boot')"
      :desc="$t('optBootApplyDesc', 'Turns your settings back on after a restart.')" @info="onInfo"></setting-row>
    <option-row data-opt="apply" clickable icon="play_arrow" :title="$t('optApply', 'Apply now')"
      :desc="$t('optApplyDesc', 'Applies every saved setting again.')" @click="apply"></option-row>
    <option-row data-opt="restore" clickable icon="settings_backup_restore" :title="$t('optRestore', 'Restore all')"
      :desc="$t('optRestoreDesc', 'Puts the original values back.')" @click="restoreAll"></option-row>
  </div>

  <div class="pp-section-title">{{ $t('secAppearance', 'Appearance') }}</div>
  <div class="pp-card">
    <div class="pp-option-group">
      <option-row icon="wallpaper" :title="$t('optBanner', 'Custom Banner')" :desc="$t('optBannerDesc')"
        :ext="$t('optBannerExt')" @info="onInfo"></option-row>
      <div class="pp-banner-actions">
        <button type="button" class="pp-btn" @click="pickBanner"><pp-icon name="upload"></pp-icon><span>{{ $t('btnBannerUpload', 'Upload') }}</span></button>
        <button type="button" class="pp-btn" @click="resetBanner"><pp-icon name="delete"></pp-icon><span>{{ $t('btnBannerReset', 'Reset') }}</span></button>
        <input type="file" ref="fileInput" style="display:none" accept="image/gif,image/jpeg,image/png,image/webp" @change="onBannerFile" />
      </div>
    </div>
    <option-row icon="bottom_navigation" :title="$t('optNavStyle', 'Floating Navigation Bar')" :desc="$t('optNavStyleDesc')"
      :ext="$t('optNavStyleExt')" @info="onInfo">
      <switch-ctl :model-value="S.floatingNav" @update:model-value="nav"></switch-ctl>
    </option-row>
    <option-row icon="palette" :title="$t('optMonet', 'Dynamic Color (Monet)')" :desc="$t('optMonetDesc')"
      :ext="$t('optMonetExt')" @info="onInfo">
      <switch-ctl :model-value="S.monetOn" @update:model-value="monet"></switch-ctl>
    </option-row>
    <option-row data-opt="language" clickable icon="translate" :title="$t('optLang', 'Language')" :desc="$t('optLangDesc')"
      @click="S.langDialog = true">
      <pp-icon name="chevron_right" class="option-arrow"></pp-icon>
    </option-row>
  </div>

  <div class="pp-section-title">{{ $t('secLog', 'Activity log') }}</div>
  <div class="pp-card">
    <option-row clickable icon="save" :title="$t('optSaveLog', 'Save Log')" :desc="$t('optSaveLogDesc')" @click="saveLog">
      <pp-icon name="chevron_right" class="option-arrow"></pp-icon>
    </option-row>
    <div class="log-list">
      <div v-if="!S.log.length" class="list-state">{{ $t('logEmpty', 'Nothing logged yet.') }}</div>
      <div v-for="(e, i) in S.log" :key="i" class="log-line" :class="{ 'log-fail': e.status === 'FAIL' }">
        <span class="log-time">{{ e.time }}</span><span>{{ e.message }}</span>
      </div>
    </div>
  </div>
</div>`,
};

const NAV_ITEMS = [
  { id: 'home', icon: 'home', key: 'navHome' },
  { id: 'config', icon: 'tune', key: 'navConfig' },
  { id: 'isolate', icon: 'shield', key: 'navIsolate' },
  { id: 'prioritize', icon: 'rocket_launch', key: 'navBoost' },
  { id: 'settings', icon: 'settings', key: 'navSettings' }
];
const BottomNav = {
  setup() {
    const go = (id) => {
      S.activeTab = id;
      S.navHidden = false;
      window.scrollTo(0, 0);
      if (id === 'isolate' || id === 'prioritize') loadApps();
    };
    return { S, NAV_ITEMS, go };
  },
  template: `
<nav class="bottom-navigation" :class="{ 'nav-hidden': S.navHidden }">
  <button v-for="item in NAV_ITEMS" :key="item.id" type="button" class="nav-button"
    :class="{ active: S.activeTab === item.id }" :data-target="item.id" @click="go(item.id)">
    <span class="nav-icon-wrap"><span class="nav-indicator"></span><pp-icon :name="item.icon"></pp-icon></span>
    <span class="nav-label">{{ $t(item.key) }}</span>
  </button>
</nav>`,
};

const LANGUAGES = [
  { id: 'en', name: 'English' },
  { id: 'id', name: 'Bahasa Indonesia' },
  { id: 'jv', name: 'Boso Jowo' },
  { id: 'ja', name: '日本語' },
  { id: 'ar', name: 'العربية' },
  { id: 'ru', name: 'Русский' }
];

const LangDialog = {
  setup() {
    const close = () => { S.langDialog = false; };
    const onScrim = (e) => { if (e.target === e.currentTarget) close(); };
    const pick = (lang) => { loadLanguage(lang); close(); };
    return { S, LANGUAGES, close, onScrim, pick };
  },
  template: [
    '<div class="dialog-scrim" :class="{ active: S.langDialog }" @click="onScrim">',
    '  <div class="dialog-container">',
    '    <div class="dialog-header">',
    '      <h3 class="dialog-title">{{ $t(\'langTitle\', \'Select Language\') }}</h3>',
    '      <button class="icon-button" @click="close">',
    '        <pp-icon name="close"></pp-icon>',
    '      </button>',
    '    </div>',
    '    <div class="language-list">',
    '      <div v-for="lang in LANGUAGES" :key="lang.id" class="language-option"',
    '        :class="{ selected: S.lang === lang.id }" @click="pick(lang.id)">',
    '        <span>{{ lang.name }}</span>',
    '        <pp-icon name="check_circle" class="check-icon"></pp-icon>',
    '      </div>',
    '    </div>',
    '  </div>',
    '</div>'
  ].join('\n')
};

const InfoDialog = {
  setup() {
    const close = () => { S.info.open = false; };
    const onScrim = (e) => { if (e.target === e.currentTarget) close(); };
    return { S, close, onScrim };
  },
  template: [
    '<div class="info-dialog-scrim" :class="{ active: S.info.open }" @click="onScrim">',
    '  <div class="info-dialog-container">',
    '    <div class="info-dialog-icon">',
    '      <pp-icon :name="S.info.icon || \'info\'"></pp-icon>',
    '    </div>',
    '    <h3 class="info-dialog-title">{{ S.info.title }}</h3>',
    '    <div class="info-dialog-desc">{{ S.info.desc }}</div>',
    '    <button class="info-dialog-btn" @click="close">{{ $t(\'btnGotIt\', \'Got it\') }}</button>',
    '  </div>',
    '</div>'
  ].join('\n')
};

const PickerSheet = {
  setup() {
    watch(() => S.picker.open, async (open) => {
      if (open) {
        await nextTick();
        try {
          const sel = document.querySelector('.sheet-options .picker-option.selected');
          if (sel) sel.scrollIntoView({ block: 'center' });
        } catch (e) { /* abaikan */ }
      }
    });
    const close = () => { S.picker.open = false; };
    const onScrim = (e) => { if (e.target === e.currentTarget) close(); };
    const pick = (o) => {
      S.picker.open = false;
      if (pickerCb.fn) pickerCb.fn(o.value, o.text);
    };
    return { S, close, onScrim, pick };
  },
  template: [
    '<div class="sheet-scrim" :class="{ active: S.picker.open }" @click="onScrim">',
    '  <div class="sheet-container">',
    '    <div class="sheet-grabber"></div>',
    '    <div class="sheet-title">{{ S.picker.title }}</div>',
    '    <div class="sheet-options">',
    '      <div v-for="o in S.picker.options" :key="o.value" class="picker-option"',
    '        :class="{ selected: o.value === S.picker.value }" @click="pick(o)">',
    '        <span class="picker-option-text">{{ o.text }}</span>',
    '        <pp-icon name="check" class="picker-check"></pp-icon>',
    '      </div>',
    '    </div>',
    '  </div>',
    '</div>'
  ].join('\n')
};


const App = {
  setup() {
    const headerTitle = computed(() => {
      const item = NAV_ITEMS.find((n) => n.id === S.activeTab);
      return S.activeTab !== 'home' && item ? t(item.key, 'PingPimp') : 'PingPimp';
    });

    async function init() {
      try {
        const saved = await loadUiSettings();
        applyMonet(saved.monet !== 'off');
        applyNav(saved.nav === 'floating');
        await loadLanguage(saved.lang || lsGet('pingpimp_lang') || 'en');
      } finally {
        if (window.__PP_BOOT__) window.__PP_BOOT__.ready();
      }
      updateDeviceInfo();
      setBannerSrc();
      setInterval(rotateBannerMessage, 7000);
      run('cat /proc/sys/net/ipv4/tcp_available_congestion_control').then((r) => { S.algos = r.out.split(/\s+/).filter(Boolean); });
      await refresh();
      await loadLog();
      setInterval(async () => {
        if (document.hidden) return;
        await refresh();
        if (S.activeTab === 'settings') await loadLog();
      }, 10000);
    }
    onMounted(init);
    return { S, headerTitle };
  },
  template: `
<header><div class="header-title"><span class="header-text">{{ headerTitle }}</span></div></header>
<main class="main">
  <div id="tab-home" class="tab-content" :class="{ active: S.activeTab === 'home' }"><home-tab></home-tab></div>
  <div id="tab-config" class="tab-content" :class="{ active: S.activeTab === 'config' }"><config-tab></config-tab></div>
  <div id="tab-isolate" class="tab-content" :class="{ active: S.activeTab === 'isolate' }">
    <app-list-tab type="isolate" icon="shield" title-key="tabIsolateTitle" desc-key="tabIsolateDesc" placeholder-key="searchIsolate"></app-list-tab>
  </div>
  <div id="tab-prioritize" class="tab-content" :class="{ active: S.activeTab === 'prioritize' }">
    <app-list-tab type="prioritize" icon="rocket_launch" title-key="tabBoostTitle" desc-key="tabBoostDesc" placeholder-key="searchBoost"></app-list-tab>
  </div>
  <div id="tab-settings" class="tab-content" :class="{ active: S.activeTab === 'settings' }"><settings-tab></settings-tab></div>
</main>
<bottom-nav></bottom-nav>
<lang-dialog></lang-dialog>
<info-dialog></info-dialog>
<picker-sheet></picker-sheet>`,
};

const app = createApp(App);
app.config.globalProperties.$t = t;
for (const [name, component] of Object.entries({
  'pp-icon': PPIcon, 'switch-ctl': SwitchCtl, 'option-row': OptionRow, 'select-ctl': SelectCtl,
  'source-toggle': SourceToggle, 'setting-row': SettingRow, 'dns-row': DnsRow, 'home-tab': HomeTab,
  'app-list-tab': AppListTab, 'config-tab': ConfigTab, 'settings-tab': SettingsTab,
  'bottom-nav': BottomNav, 'lang-dialog': LangDialog, 'info-dialog': InfoDialog, 'picker-sheet': PickerSheet,
})) app.component(name, component);
app.mount('#app');
