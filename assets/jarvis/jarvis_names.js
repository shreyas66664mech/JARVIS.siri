/* NAMES_V1: what JARVIS calls you, what you call JARVIS, and the button that connects the laptop.
   The rules live in the app (Names.java); this page only asks the app, so voice, panel and dashboard always agree. */
(() => {
  const ask = (f, ...a) => { try { return AJ && AJ[f] ? AJ[f](...a) : null; } catch { return null; } };
  const info = () => { try { return JSON.parse(ask("names") || "null"); } catch { return null; } };
  let bot = store.get("jarvis.botName", "") || "";
  const custom = () => !!bot && bot.toLowerCase() !== "jarvis";
  const dotted = () => /^[a-z]{2,9}$/i.test(bot) ? bot.toUpperCase().split("").join(".") + "." : bot.toUpperCase();
  const out = s => !custom() ? String(s ?? "") : String(s ?? "").replace(/J\.A\.R\.V\.I\.S\./g, dotted())
    .replace(/(?<!\bfor )(?<!\bAllow )\b(JARVIS|Jarvis|jarvis)\b(?! (?:app|auto send|tile|pet)\b)/g, m => m === "JARVIS" ? bot.toUpperCase() : bot);
  const canon = t => custom() ? ask("canon", String(t || "")) || t : t;

  /* every text that stands on the page */
  const first = new WeakMap();
  function paint(root) {
    if (!root) return;
    const w = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
    for (let n; (n = w.nextNode());) {
      const p = n.parentElement;
      if (!p || p.closest("script,style,[data-keep],#msg,#you,#heard,#uname")) continue;
      const was = first.get(n), src = was && n.data === was.shown ? was.src : n.data;
      if (!/jarvis|J\.A\.R\.V/i.test(src)) continue;
      const shown = out(src);
      first.set(n, {src, shown});
      if (n.data !== shown) n.data = shown;
    }
  }
  function all() {
    paint(document.body);
    document.title = out("J.A.R.V.I.S. // SR-OS");
    $("typed").placeholder = out("Type a command for J.A.R.V.I.S. ...");
  }
  window.__ajNames = (owner, name) => {
    if (owner) { uname = owner; store.set("jarvis.name", owner); }
    bot = name && name.toLowerCase() !== "jarvis" ? name : "";
    store.set("jarvis.botName", bot);
    $("uname").textContent = (uname || "BOSS").toUpperCase();
    all();
  };

  /* said and shown */
  const _say = say; say = t => _say(out(t));
  const _speak = speak; speak = (t, ...r) => _speak(out(t), ...r);
  const _draw = drawModes; drawModes = function () { _draw.apply(this, arguments); paint($("modes")); };
  const _help = showHelp; showHelp = function () { const r = _help.apply(this, arguments); paint($("helpGrid")); return r; };

  /* heard and typed */
  const _phrase = onPhrase; onPhrase = t => _phrase(canon(t));
  const _handle = handle;
  handle = async function (text, tapAt = 0) {
    text = canon(text);
    const a = ask("takes", String(text || ""));          // "call me Tony", "your name is Ultron", "connect my laptop"
    if (a === "yes") { you(text); return; }
    if (a) { you(text); say(a); speak(a, "en-IN"); return; }
    return _handle.call(this, text, tapAt);
  };

  /* settings */
  window.jarvisNames = {
    open() {
      const i = info();
      $("sbot").value = custom() ? bot : "JARVIS"; $("serr").textContent = "";
      $("slink").textContent = !i ? "" : i.linked ? "Connected with a laptop. Scan again to use another one." : "Not connected yet.";
      $("scanB").style.display = i ? "" : "none";
    },
    save(owner, name) {
      const r = ask("saveNames", owner, name);
      if (r) return r;
      if (r === null) window.__ajNames(owner, name);      // not in the app
      return "";
    }
  };
  $("scanB").addEventListener("click", () => {
    const e = ask("connectLaptop");
    if (e) $("serr").textContent = e; else $("sdlg").classList.remove("open");
  });
  const v = $("vcOpen2"); if (v) $("hush").after(v);       // the gear took the place of the old button row

  const i = info();
  if (i) window.__ajNames(i.owner, i.bot); else all();
})();
