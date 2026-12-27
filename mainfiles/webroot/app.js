"use strict";
const BIN = "/data/adb/modules/PingPimp/system/bin/PingPimp";
const EN = {
  merge: "Merge is not available in the WebUI. Reinstall the module and choose Application to use Merge.",
  status: "Status", apply: "Apply now", restore: "Restore all", tweaks: "Tweaks", preset: "Preset",
  auto: "Smart Auto", boot: "Apply on boot", dnshint: 'Use "default" for the system setting. Wi-Fi and mobile apply with Smart Auto.',
  manual: "Manual", mobile: "Mobile", apps: "Apps", appshint: "Package names, comma separated.",
  isolated: "Blocked", boosted: "Prioritized",
};

let serial = 0;
function exec(command) {
  return new Promise((resolve) => {
    if (!window.ksu) return resolve({ code: 1, out: "", err: "Root bridge unavailable" });
    const name = "pp_cb_" + Date.now() + "_" + serial++;
    window[name] = (code, out, err) => { delete window[name]; resolve({ code, out, err }); };
    window.ksu.exec(command, "{}", name);
  });
}
const quote = (s) => "'" + String(s).replaceAll("'", "'\\''") + "'";
const pp = (...args) => exec([BIN, ...args.map(quote)].join(" "));
const $ = (id) => document.getElementById(id);
const fields = [...document.querySelectorAll("[data-key]")];

function fail(result) {
  const box = $("error");
  box.hidden = result.code === 0;
  box.textContent = result.code === 0 ? "" : result.err || "exit " + result.code;
}

async function refresh() {
  const result = await pp("status");
  if (result.code !== 0) return fail(result);
  const values = Object.fromEntries(
    result.out.split("\n").filter((l) => l.includes("=")).map((l) => [l.slice(0, l.indexOf("=")), l.slice(l.indexOf("=") + 1)]),
  );
  for (const field of fields) {
    const value = values["cfg." + field.dataset.key];
    if (value === undefined || field === document.activeElement) continue;
    if (field.type === "checkbox") field.checked = value === "1";
    else field.value = value;
  }
  const state = [["daemon", values.running === "1" ? "running" : "stopped"], ["paused", values.paused === "1" ? "yes" : "no"]];
  for (const [k, v] of Object.entries(values)) if (k.startsWith("st.")) state.push([k.slice(3), v]);
  $("status").textContent = state.map(([k, v]) => k + ": " + v).join("\n");
  const log = await pp("log");
  $("log").textContent = log.out.split("\n").filter(Boolean).slice(-60).reverse()
    .map((l) => { const [t, s, ...m] = l.split("|"); return new Date(t * 1000).toLocaleTimeString() + " " + s + " " + m.join("|"); })
    .join("\n");
}

async function init() {
  const tcp = await exec("cat /proc/sys/net/ipv4/tcp_available_congestion_control");
  for (const algo of tcp.out.split(/\s+/).filter(Boolean)) $("tcp").add(new Option(algo, algo));
  for (const field of fields) {
    field.addEventListener("change", async () => {
      const value = field.type === "checkbox" ? (field.checked ? "1" : "0") : field.value.trim();
      fail(await pp("set", field.dataset.key, value));
      field.blur();
      await refresh();
    });
  }
  $("apply").addEventListener("click", async () => { fail(await pp("apply")); await refresh(); });
  $("restore").addEventListener("click", async () => {
    if (!confirm("Restore?")) return;
    fail(await pp("restore"));
    await refresh();
  });
  $("lang").addEventListener("click", () => {
    for (const el of document.querySelectorAll("[data-t]")) {
      el.dataset.id ??= el.textContent;
      el.textContent = $("lang").textContent === "EN" ? EN[el.dataset.t] : el.dataset.id;
    }
    $("lang").textContent = $("lang").textContent === "EN" ? "ID" : "EN";
  });
  await refresh();
  setInterval(refresh, 10000);
}
init();
