const shapes = {
  wifi: <><path d="M2.5 8.5a13.5 13.5 0 0 1 19 0M5.8 12a8.8 8.8 0 0 1 12.4 0M9.2 15.5a4 4 0 0 1 5.6 0"/><circle cx="12" cy="19.2" r="1" fill="currentColor" stroke="none"/></>,
  mobile: <><rect x="6.5" y="2.5" width="11" height="19" rx="2"/><path d="M9 5h6M10.5 18.5h3"/></>,
  ethernet: <><path d="M3 8h18v9H3zM7 8V5m5 3V4m5 4V5M7 12v2m5-2v2m5-2v2"/><path d="M8 17v3h8v-3"/></>,
  dns: <><rect x="3" y="3" width="18" height="7" rx="1.5"/><rect x="3" y="14" width="18" height="7" rx="1.5"/><path d="M7 6.5h.01M7 17.5h.01M11 6.5h7M11 17.5h7"/></>,
  tcp: <><circle cx="5" cy="6" r="2"/><circle cx="19" cy="12" r="2"/><circle cx="5" cy="18" r="2"/><path d="M7 6h4a4 4 0 0 1 4 4v.5M7 18h4a4 4 0 0 0 4-4v-.5"/></>,
  firewall: <><path d="M12 2.5 20 6v5.5c0 5.2-3.4 8.5-8 10-4.6-1.5-8-4.8-8-10V6z"/><path d="m8.5 12 2.2 2.2 4.8-5"/></>,
  tuning: <><path d="M4 6h16M4 12h16M4 18h16"/><circle cx="9" cy="6" r="2" fill="#111318"/><circle cx="15" cy="12" r="2" fill="#111318"/><circle cx="8" cy="18" r="2" fill="#111318"/></>,
  auto: <><path d="M4 12h4l2.2-6 3.6 12L16 12h4"/><circle cx="12" cy="12" r="9"/></>,
  saving: <><path d="M5 3h12l3 3v15H4V4a1 1 0 0 1 1-1Z"/><path d="M8 3v6h8V3M8 21v-7h8v7"/></>,
  merge: <><path d="M5 4v4a4 4 0 0 0 4 4h6a4 4 0 0 1 4 4v4M5 20v-4a4 4 0 0 1 4-4M15 4h4M16 2l3 2-3 2M16 18l3 2-3 2"/></>,
  speed: <><path d="M4 17a9 9 0 1 1 16 0"/><path d="m12 14 4-5M6 17h12"/><circle cx="12" cy="14" r="1" fill="currentColor" stroke="none"/></>,
  pause: <><circle cx="12" cy="12" r="9"/><path d="M9 8v8m6-8v8" strokeWidth="2.5"/></>,
  boot: <><path d="M12 3v9m-5.5-5.5a8 8 0 1 0 11 0"/><path d="M18 4h3v3"/></>,
};

export default function NetworkIcon({ name }) {
  return <svg viewBox="0 0 24 24" width="24" height="24" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" data-icon={name} aria-hidden="true" focusable="false">{shapes[name]}</svg>;
}
