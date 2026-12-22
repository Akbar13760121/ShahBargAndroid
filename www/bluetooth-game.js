/* ==========================================================
 * ShahBarg 2-Player Bluetooth Game Layer (Host-Authoritative)
 * Uses native Capacitor plugin: window.Capacitor.Plugins.BluetoothGame
 * ========================================================== */
(function () {
  const TARGET = 62;
  const SUR_VALUE = 5;
  const SUR_LIMIT = 50;
  const TURN_SECONDS = 30;
  const SUITS = "SHDC";
  const RANKS = "A23456789TJQK";

  let btRole = null; // "host" | "guest" | null
  let btActive = false;
  let btGame = null;
  let btGuestState = null;
  let btListenersBound = false;
  let btProfileCache = { name: "بازیکن", avatar: 0, wins: 0, losses: 0 };

  function getPlugin() {
    try {
      return window.Capacitor &&
        window.Capacitor.Plugins &&
        window.Capacitor.Plugins.BluetoothGame
        ? window.Capacitor.Plugins.BluetoothGame
        : null;
    } catch {
      return null;
    }
  }

  function nowSec() {
    return Date.now() / 1000;
  }
  function rank(card) {
    return card[0];
  }
  function number(card) {
    const r = rank(card);
    if (r === "A") return 1;
    if (r === "T") return 10;
    if (r >= "2" && r <= "9") return parseInt(r, 10);
    return 0;
  }
  function clubs(cards) {
    let n = 0;
    for (const c of cards) if (c[1] === "C") n++;
    return n;
  }
  function options(card, board) {
    const r = rank(card);
    if (r === "J") {
      const take = board.filter((c) => rank(c) !== "Q" && rank(c) !== "K");
      return take.length ? [take] : [];
    }
    if (r === "Q" || r === "K") {
      return board.filter((c) => rank(c) === r).map((c) => [c]);
    }
    const need = 11 - number(card);
    const nums = board.filter((c) => number(c) > 0);
    const results = [];
    function find(start, remaining, selected) {
      if (remaining === 0) {
        results.push(selected);
        return;
      }
      for (let i = start; i < nums.length; i++) {
        const val = number(nums[i]);
        if (val <= remaining) {
          find(i + 1, remaining - val, selected.concat(nums[i]));
        }
      }
    }
    find(0, need, []);
    return results;
  }
  function sameSet(a, b) {
    if (a.length !== b.length) return false;
    const s = new Set(a);
    return b.every((x) => s.has(x));
  }
  function shuffle(arr) {
    for (let i = arr.length - 1; i > 0; i--) {
      const j = Math.floor(Math.random() * (i + 1));
      const tmp = arr[i];
      arr[i] = arr[j];
      arr[j] = tmp;
    }
    return arr;
  }

  function myProfile() {
    try {
      const raw = localStorage.getItem("shahLocalProfile_v1");
      if (raw) {
        const p = JSON.parse(raw);
        if (p && p.name) return p;
      }
    } catch {}
    return btProfileCache;
  }

  function deal(g) {
    for (let r = 0; r < 4; r++) {
      for (let i = 0; i < 2; i++) {
        const seat = (g.dealer + 1 + i) % 2;
        if (g.deck.length) g.hands[seat].push(g.deck.pop());
      }
    }
    g.phase += 1;
  }

  function startRound(g) {
    const deck = [];
    for (const s of SUITS) for (const r of RANKS) deck.push(r + s);
    shuffle(deck);
    g.deck = deck;
    g.hands = [[], []];
    g.board = [];
    g.taken = [[], []];
    g.sur = [0, 0];
    g.last = null;
    g.phase = 0;
    g.round += 1;
    g.turn = (g.dealer + 1) % 2;
    g.status = "playing";
    g.ready = [];
    g.report = null;
    g.winner = null;

    deal(g);

    const rejected = [];
    while (g.board.length < 4 && deck.length) {
      const c = deck.pop();
      if (rank(c) === "J") rejected.push(c);
      else g.board.push(c);
    }
    deck.push(...rejected);
    shuffle(deck);

    g.message = "دور جدید (بلوتوث) آغاز شد";
    g.deadline = nowSec() + TURN_SECONDS;
    g.move += 1;
    g.version += 1;
    g.event = { type: "deal", id: g.move };
  }

  function endRound(g) {
    if (g.last !== null) {
      g.taken[g.last].push(...g.board);
      g.board = [];
    }
    const report = [];
    for (let t = 0; t < 2; t++) {
      const cards = g.taken[t];
      const aces = cards.filter((c) => rank(c) === "A").length;
      const jacks = cards.filter((c) => rank(c) === "J").length;
      const two = cards.includes("2C") ? 2 : 0;
      const ten = cards.includes("TD") ? 3 : 0;
      const cc = clubs(cards);
      const bonus = cc >= 7 ? 7 : 0;
      const sur = g.sur[t] * SUR_VALUE;
      const total = aces + jacks + two + ten + bonus + sur;
      g.score[t] += total;
      report.push({ aces, jacks, two, ten, clubs: cc, bonus, sur, total });
    }
    g.report = report;
    g.dealer = (g.dealer + 1) % 2;
    g.deadline = 0;
    const a = g.score[0];
    const b = g.score[1];
    if (Math.max(a, b) >= TARGET && a !== b) {
      g.winner = a > b ? 0 : 1;
      g.status = "finished";
      g.message = "🏆 بازی به پایان رسید";
    } else {
      g.status = "result";
      g.message = "دور به پایان رسید";
    }
  }

  function applyPlay(g, seat, card, selected) {
    if (g.status !== "playing") throw new Error("بازی فعال نیست");
    if (seat !== g.turn) throw new Error("نوبت شما نیست");
    if (!g.hands[seat].includes(card)) throw new Error("کارت نامعتبر است");
    if (!Array.isArray(selected)) throw new Error("انتخاب نامعتبر");
    if (new Set(selected).size !== selected.length) throw new Error("انتخاب تکراری");
    if (!selected.every((c) => g.board.includes(c))) throw new Error("کارت انتخابی روی زمین نیست");

    const valid = options(card, g.board);
    if (valid.length) {
      if (!valid.some((combo) => sameSet(combo, selected))) {
        throw new Error("ترکیب انتخابی صحیح نیست");
      }
    } else if (selected.length) {
      throw new Error("امکان برداشت وجود ندارد");
    }

    const prevBoard = g.board.slice();
    g.hands[seat].splice(g.hands[seat].indexOf(card), 1);
    const t = seat % 2;
    const pName = (g.players[seat] && g.players[seat].name) || "بازیکن";
    let effect = "drop";

    if (selected.length) {
      for (const c of selected) g.board.splice(g.board.indexOf(c), 1);
      g.taken[t].push(...selected, card);
      g.last = t;
      g.message = pName + "، " + selected.length + " کارت برداشت";
      effect = "take";
      const canSur = rank(card) !== "J" && g.score[t] < SUR_LIMIT && g.phase !== 6;
      if (g.board.length === 0 && canSur) {
        if (g.sur[1 - t] > 0) {
          g.sur[1 - t] -= 1;
          g.message = "🔥 سور حریف خنثی شد!";
        } else {
          g.sur[t] += 1;
          g.message = "🔥 سور! " + pName;
        }
        effect = "sur";
      }
    } else {
      g.board.push(card);
      g.message = pName + " یک کارت روی زمین گذاشت";
    }

    g.turn = 1 - seat;
    g.move += 1;
    g.event = {
      type: effect,
      seat,
      card,
      selected: selected.slice(),
      id: g.move,
      name: pName,
      round: g.round,
      phase: g.phase,
      before: prevBoard,
      after: g.board.slice(),
      message: g.message,
    };

    if (!g.hands[0].length && !g.hands[1].length) {
      if (g.deck.length) {
        deal(g);
        g.message += " — پخش کارت جدید";
        g.event.deal = true;
      } else {
        endRound(g);
      }
    }
    if (g.status === "playing") g.deadline = nowSec() + TURN_SECONDS;
    g.version += 1;
  }

  function liveScore(g, t) {
    const cards = g.taken[t];
    const aces = cards.filter((c) => rank(c) === "A").length;
    const jacks = cards.filter((c) => rank(c) === "J").length;
    const two = cards.includes("2C") ? 2 : 0;
    const ten = cards.includes("TD") ? 3 : 0;
    const cc = clubs(cards);
    const bonus = cc >= 7 ? 7 : 0;
    const sur = g.sur[t] * SUR_VALUE;
    const current = aces + jacks + two + ten + bonus + sur;
    const confirmed = g.score[t];
    return {
      aces, jacks, two, ten, clubCount: cc, bonus, sur, current, confirmed,
      total: g.status === "playing" ? confirmed + current : confirmed,
    };
  }

  function buildStateFor(g, seat) {
    const choices = {};
    if (g.status === "playing" && g.turn === seat) {
      for (const c of g.hands[seat]) choices[c] = options(c, g.board);
    }
    return {
      code: "BT",
      count: 2,
      players: g.players,
      me: seat,
      team: seat,
      hand: g.hands[seat],
      handCounts: [g.hands[0].length, g.hands[1].length],
      board: g.board,
      score: g.score,
      sur: g.sur,
      clubs: [clubs(g.taken[0]), clubs(g.taken[1])],
      taken: [g.taken[0].length, g.taken[1].length],
      turn: g.turn,
      phase: g.phase,
      round: g.round,
      deck: g.deck.length,
      status: g.status,
      message: g.message,
      choices,
      history: [],
      live: [liveScore(g, 0), liveScore(g, 1)],
      target: TARGET,
      winner: g.winner,
      report: g.report,
      chat: g.chat,
      seconds: Math.max(0, (g.deadline || 0) - nowSec()),
      ready: g.ready.includes(seat),
      move: g.move,
      version: g.version,
      event: g.event,
    };
  }

  async function sendPacket(obj) {
    const plugin = getPlugin();
    if (!plugin) return;
    await plugin.sendMessage({ data: JSON.stringify(obj) });
  }

  function pushStateToGuest() {
    if (btRole === "host" && btGame && btActive) {
      sendPacket({ kind: "state", state: buildStateFor(btGame, 1) }).catch(() => {});
    }
  }

  function makeHostGame(guestProfile) {
    const hostProf = myProfile();
    const g = {
      players: [
        { name: hostProf.name || "میزبان", avatar: hostProf.avatar || 0, wins: hostProf.wins || 0, losses: hostProf.losses || 0 },
        { name: (guestProfile && guestProfile.name) || "مهمان", avatar: (guestProfile && guestProfile.avatar) || 1, wins: 0, losses: 0 },
      ],
      score: [0, 0],
      dealer: Math.floor(Math.random() * 2),
      round: 0,
      version: 0,
      move: 0,
      status: "playing",
      hands: [[], []],
      board: [],
      taken: [[], []],
      sur: [0, 0],
      deck: [],
      turn: 0,
      phase: 0,
      last: null,
      report: null,
      winner: null,
      ready: [],
      chat: [],
      message: "بازی بلوتوثی شروع شد",
      event: null,
      deadline: 0,
    };
    startRound(g);
    btGame = g;
    pushStateToGuest();
    if (typeof window.onBluetoothGameReady === "function") {
      window.onBluetoothGameReady();
    }
  }

  function bindListeners() {
    const plugin = getPlugin();
    if (!plugin || btListenersBound) return;
    btListenersBound = true;

    plugin.addListener("btStatus", (ev) => {
      const box = document.getElementById("btStatusText");
      if (box && ev && ev.message) box.textContent = ev.message;

      if (ev.state === "connected") {
        btActive = true;
        btRole = ev.role || btRole;
        const p = myProfile();
        if (btRole === "guest") {
          sendPacket({ kind: "hello", profile: { name: p.name, avatar: p.avatar } }).catch(() => {});
          if (typeof window.toast === "function") window.toast("به میزبان متصل شدی! در حال شروع بازی...");
        } else if (btRole === "host") {
          if (typeof window.toast === "function") window.toast("حریف متصل شد! در حال شروع بازی...");
        }
      } else if (ev.state === "disconnected" || ev.state === "error") {
        if (btActive && typeof window.toast === "function") {
          window.toast(ev.message || "اتصال بلوتوث قطع شد");
        }
        btActive = false;
        btGame = null;
        btGuestState = null;
        btRole = null;
      }
    });

    plugin.addListener("btMessage", (ev) => {
      if (!ev || !ev.data) return;
      let msg;
      try { msg = JSON.parse(ev.data); } catch { return; }

      if (btRole === "host") {
        if (msg.kind === "hello") {
          makeHostGame(msg.profile);
        } else if (msg.kind === "action" && btGame) {
          try {
            if (msg.action === "play") {
              applyPlay(btGame, 1, msg.card, msg.selected || []);
            } else if (msg.action === "next" && btGame.status === "result") {
              if (!btGame.ready.includes(1)) btGame.ready.push(1);
              if (btGame.ready.includes(0) && btGame.ready.includes(1)) startRound(btGame);
              else { btGame.version++; btGame.message = "حریف آماده است؛ منتظر تأیید شما..."; }
            } else if (msg.action === "chat") {
              const t = String(msg.text || "").trim().slice(0, 100);
              if (t) {
                btGame.chat.push({ name: btGame.players[1].name, text: t, seat: 1 });
                btGame.chat = btGame.chat.slice(-30);
                btGame.version++;
              }
            } else if (msg.action === "leave") {
              btActive = false;
              btGame = null;
              if (typeof window.toast === "function") window.toast("حریف از بازی بلوتوثی خارج شد");
              return;
            }
            pushStateToGuest();
          } catch {}
        }
      } else if (btRole === "guest") {
        if (msg.kind === "state" && msg.state) {
          const first = !btGuestState;
          btGuestState = msg.state;
          if (first && typeof window.onBluetoothGameReady === "function") {
            window.onBluetoothGameReady();
          }
        }
      }
    });
  }

  window.shahBt = {
    isActive: () => btActive && (btRole === "host" ? !!btGame : !!btGuestState),
    openModal: async () => {
      bindListeners();
      const m = document.getElementById("btModal");
      if (m) m.hidden = false;
      await window.shahBt.refreshDevices();
    },
    refreshDevices: async () => {
      const list = document.getElementById("btDeviceList");
      const status = document.getElementById("btStatusText");
      const plugin = getPlugin();
      if (!plugin) {
        if (status) status.textContent = "حالت بلوتوث فقط داخل اپ اندروید جدید فعال است.";
        if (list) list.replaceChildren();
        return;
      }
      try {
        const res = await plugin.getPairedDevices();
        if (!res.enabled) {
          if (status) status.textContent = "ابتدا بلوتوث گوشی را روشن کنید.";
          if (list) list.replaceChildren();
          return;
        }
        if (status) status.textContent = "برای اتصال، گوشی دیگر باید قبلاً در تنظیمات بلوتوث Pair شده باشد.";
        if (list) {
          list.replaceChildren();
          if (!res.devices || !res.devices.length) {
            const empty = document.createElement("div");
            empty.className = "chatLine";
            empty.textContent = "هیچ دستگاه Pair شده‌ای پیدا نشد.";
            list.append(empty);
          } else {
            res.devices.forEach((d) => {
              const btn = document.createElement("button");
              btn.className = "btn wide";
              btn.style.marginBottom = "8px";
              btn.textContent = "🔵 اتصال به " + d.name;
              btn.onclick = () => window.shahBt.connect(d.address);
              list.append(btn);
            });
          }
        }
      } catch (e) {
        if (status) status.textContent = (e && e.message) || "خطا در خواندن دستگاه‌های بلوتوث";
      }
    },
    host: async () => {
      bindListeners();
      const plugin = getPlugin();
      if (!plugin) return;
      btRole = "host";
      try {
        await plugin.startHost();
      } catch (e) {
        const status = document.getElementById("btStatusText");
        if (status) status.textContent = (e && e.message) || "خطا";
      }
    },
    connect: async (address) => {
      bindListeners();
      const plugin = getPlugin();
      if (!plugin) return;
      btRole = "guest";
      try {
        await plugin.connectHost({ address });
      } catch (e) {
        const status = document.getElementById("btStatusText");
        if (status) status.textContent = (e && e.message) || "خطا";
      }
    },
    disconnect: async () => {
      const plugin = getPlugin();
      if (plugin) {
        try { await plugin.disconnect(); } catch {}
      }
      btActive = false;
      btGame = null;
      btGuestState = null;
      btRole = null;
    },
    api: async (action, data) => {
      if (action === "state") {
        if (btRole === "host" && btGame) return buildStateFor(btGame, 0);
        if (btRole === "guest" && btGuestState) return btGuestState;
        throw new Error("در انتظار شروع بازی بلوتوثی...");
      }
      if (btRole === "host" && btGame) {
        if (action === "play") {
          if (data.move !== btGame.move) throw new Error("وضعیت بازی تغییر کرده است");
          applyPlay(btGame, 0, data.card, data.selected || []);
          pushStateToGuest();
          return { ok: true };
        }
        if (action === "next") {
          if (btGame.status !== "result") throw new Error("دور بعد قابل شروع نیست");
          if (!btGame.ready.includes(0)) btGame.ready.push(0);
          if (btGame.ready.includes(0) && btGame.ready.includes(1)) startRound(btGame);
          else { btGame.version++; btGame.message = "منتظر تأیید حریف..."; }
          pushStateToGuest();
          return { ok: true };
        }
        if (action === "chat") {
          const t = String(data.text || "").trim().slice(0, 100);
          if (!t) throw new Error("پیام خالی است");
          btGame.chat.push({ name: btGame.players[0].name, text: t, seat: 0 });
          btGame.chat = btGame.chat.slice(-30);
          btGame.version++;
          pushStateToGuest();
          return { ok: true };
        }
        if (action === "leave") {
          await sendPacket({ kind: "action", action: "leave" }).catch(() => {});
          await window.shahBt.disconnect();
          return { ok: true };
        }
      } else if (btRole === "guest") {
        if (action === "leave") {
          await sendPacket({ kind: "action", action: "leave" }).catch(() => {});
          await window.shahBt.disconnect();
          return { ok: true };
        }
        await sendPacket({ kind: "action", action, ...data });
        return { ok: true };
      }
      throw new Error("اتصال بلوتوث فعال نیست");
    },
  };
})();
