// Single source of truth for site copy and links.
// Text lives here; components only render it.

export const urls = {
  repo: 'https://github.com/fuckyoustan/PingPimp',
  releases: 'https://github.com/fuckyoustan/PingPimp/releases',
  issues: 'https://github.com/fuckyoustan/PingPimp/issues',
  license: 'https://github.com/fuckyoustan/PingPimp/blob/main/LICENSE',
  telegramChannel: 'https://t.me/EverythingAboutArchive',
  telegramGroup: 'https://t.me/EverythingAboutArchiveGroup',
};

export const meta = {
  title: 'PingPimp: Android network tuning for gamers and power users',
  description:
    'PingPimp is an open source Android app to tune TCP, DNS and kernel networking, block or boost apps one by one, and merge Wi-Fi with mobile data. MIT license.',
};

export const navLinks = [
  { href: '#features', label: 'Features' },
  { href: '#screens', label: 'Screens' },
  { href: '#install', label: 'Install' },
  { href: '#faq', label: 'FAQ' },
  { href: '#community', label: 'Community' },
];

export const hero = {
  tag: 'Take absolute control of your connection.',
  lead: 'PingPimp is an open source Android app for gamers and power users. Tune TCP, DNS and kernel networking, block or boost apps one by one, and merge Wi-Fi with mobile data. Every tweak backs up what it changes.',
  cta: { primary: 'Download latest release', secondary: 'View source' },
  // order: left, right, center (center is the hero shot, z-index on top).
  // Motion params: depth = tilt multiplier, d = entrance delay, gd = glare
  // delay, bd/T = idle bob phase and period.
  phones: [
    {
      file: 'img/s2.webp',
      cls: 'ph l',
      speed: 0.07,
      depth: 1.5,
      d: '0.28s',
      gd: '2.6s',
      bd: '-2.4s',
      T: '7.8s',
      alt: 'PingPimp Tweaks screen with Smart Auto, network preset, TCP congestion control and DNS rows',
    },
    {
      file: 'img/s3.webp',
      cls: 'ph r',
      speed: 0.12,
      depth: 1.5,
      d: '0.14s',
      gd: '5.4s',
      bd: '-4.8s',
      T: '8.6s',
      alt: 'PingPimp Merge screen with a power button and merge options',
    },
    {
      file: 'img/s1.webp',
      cls: 'ph c',
      speed: 0.03,
      depth: 0.9,
      d: '0s',
      gd: '0.9s',
      bd: '-0.9s',
      T: '6.8s',
      alt: 'PingPimp Home screen with connection score, root access and device details',
      fetch: 'high',
    },
  ],
};

export const specs = [
  { small: 'Min SDK', strong: 'Android 8.0', span: 'API 26' },
  { small: 'Target SDK', strong: 'Android 17', span: 'API 37' },
  { small: 'Built with', strong: 'Kotlin, Rust', span: 'Compose UI, Rust merge engine' },
  { small: 'License', strong: 'MIT', span: 'Free and open source' },
];

export const tickerItems = [
  'iptables',
  'tc',
  'TCP congestion control',
  'conntrack',
  'ksoftirqd',
  'IRQ tuning',
  'Private DNS',
  'Per-app firewall',
  'Smart Auto',
  'Merge',
];

export const features = {
  heading: 'Four jobs, one app.',
  lead: 'From one-tap presets down to kernel-level tuning. Each job stacks on the last.',
  panels: [
    {
      cls: 't0',
      kicker: 'Tweaks',
      title: 'Presets you can read, TCP you can change.',
      body: 'Pick a ready-made preset or set the congestion control yourself. Smart Auto watches the app in front and picks a matching tweak set.',
      points: [
        'Ready-to-use presets and TCP tuning',
        'Wi-Fi DNS and mobile DNS set separately',
        'Smart Auto and the adaptive engine',
        'Data saver, IPv6 off, network state off',
      ],
    },
    {
      cls: 't1',
      kicker: 'Merge',
      title: 'Wi-Fi and mobile data, one connection.',
      body: 'One download can use every line at once. The engine is written in Rust and runs as an Android VPN, so it cannot run next to another VPN.',
      points: [
        'Joins Wi-Fi, mobile data or Ethernet',
        'Even split, or share by speed',
        'Pauses by itself when only one network works',
        'Optional start on boot',
      ],
    },
    {
      cls: 't2',
      kicker: 'Apps',
      title: 'Block or boost one app at a time.',
      body: 'The per-app firewall cuts off a noisy background app or gives a game the priority lane. Nothing else on the device changes.',
      points: [
        'Search every installed app',
        'Switch between User and System apps',
        'Boosted apps are labeled in the list',
        'Block one app without touching the rest',
      ],
    },
    {
      cls: 't3',
      kicker: 'Kernel level',
      title: 'When presets are not enough.',
      body: 'Everything runs through a persistent root shell, so each switch maps to a real command and can be restored.',
      points: [
        'NIC offload control (GRO and GSO)',
        'Pin network IRQs to the big cores',
        'Boost ksoftirqd thread priority',
        'Conntrack tuning and traffic control with tc',
      ],
    },
  ],
};

export const shots = [
  {
    file: 'img/s1.webp',
    label: 'Home',
    alt: 'Home screen with connection score, root access status and device details',
  },
  {
    file: 'img/s2.webp',
    label: 'Tweaks',
    alt: 'Tweaks screen with Smart Auto, network preset, TCP congestion control, Wi-Fi DNS and mobile DNS',
  },
  {
    file: 'img/s6.webp',
    label: 'Kernel tweaks',
    alt: 'Tweaks list with network state, data saver, IPv6, NIC offload, IRQ pinning, ksoftirqd, Wi-Fi low jitter and conntrack switches',
  },
  {
    file: 'img/s3.webp',
    label: 'Merge',
    alt: 'Merge screen with a power button, an explanation of merging and options for even split, pause by itself and start on boot',
  },
  {
    file: 'img/s4.webp',
    label: 'Apps',
    alt: 'Apps screen with a search box, User and System tabs and a list of installed apps with Boosted labels',
  },
  {
    file: 'img/s5.webp',
    label: 'Settings',
    alt: 'Settings screen with theme, language, custom banner, floating navigation bar, dynamic color and run in background',
  },
];

export const steps = [
  {
    title: 'Download',
    body: 'Get the latest release from the <a href="https://github.com/fuckyoustan/PingPimp/releases">GitHub Releases</a> page.',
  },
  {
    title: 'Install and open',
    body: 'Install the app on a device running Android 8.0 or newer, then open PingPimp.',
  },
  {
    title: 'Allow root',
    body: 'Grant root access when your root manager asks. PingPimp applies tweaks through a persistent su shell.',
  },
];

export const faqs = [
  {
    q: 'Does PingPimp need root?',
    a: 'Yes. Tweaks are applied through a persistent root shell, so you need to grant root access when your root manager asks.',
  },
  {
    q: 'Which Android versions are supported?',
    a: 'Android 8.0 (API 26) and newer. The app targets Android 17 (API 37).',
  },
  {
    q: 'Is this just placebo build.prop editing?',
    a: 'No. PingPimp drives real <code>iptables</code> rules, kernel-level routing, <code>tc</code>, conntrack and TCP tuning.',
  },
  {
    q: 'Can I undo a tweak?',
    a: 'Yes. Tweaks back up the values they change and restore them when you switch them off. Uninstalling the app removes the rest.',
  },
  {
    q: 'Will I get banned from my game?',
    a: 'PingPimp does not touch game files, but nobody can promise how a game reacts to a rooted device. Use it at your own risk.',
  },
  {
    q: 'What is the license?',
    a: 'MIT, starting with the latest version. Older releases were published under Apache-2.0.',
  },
];

export const cta = {
  heading: 'Win the match, then tell us.',
  lead: 'Questions, bug reports, or hanging out with fellow flashaholics. If PingPimp helped, a star on GitHub is appreciated.',
  buttons: [
    { icon: 'campaign', label: 'Channel', href: urls.telegramChannel },
    { icon: 'forum', label: 'Group', href: urls.telegramGroup },
    { icon: 'star', label: 'Star on GitHub', href: urls.repo },
  ],
};

export const footer = {
  name: 'PingPimp',
  line: 'Stop blaming lag.',
  columns: [
    {
      heading: 'Project',
      links: [
        { label: 'GitHub', href: urls.repo },
        { label: 'Releases', href: urls.releases },
        { label: 'Issues', href: urls.issues },
        { label: 'MIT license', href: urls.license },
      ],
    },
    {
      heading: 'Community',
      links: [
        { label: 'Telegram channel', href: urls.telegramChannel },
        { label: 'Telegram group', href: urls.telegramGroup },
      ],
    },
  ],
  fine:
    'PingPimp changes core Linux networking tables. It is designed to be reversible: tweaks back up the values they change and restore them when switched off. The author is not responsible for thermonuclear wars, missed alarms, or bans in your favorite game.',
};
