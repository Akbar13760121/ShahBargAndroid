/* ==========================================================
 * ShahBarg Offline / Standalone JS Engine (No Python Needed)
 * Ported faithfully from pasur.py + shahbarg.py
 * ========================================================== */
(function () {
  const TARGET = 62;
  const SUR_VALUE = 5;
  const SUR_LIMIT = 50;
  const NO_SUR_LAST_HAND = true;
  const CANCEL_SUR = true;
  const TURN_SECONDS = 30;
  const SUITS = "SHDC";
  const RANKS = "A23456789TJQK";

  const PROFILE_KEY = "shahLocalProfile_v1";
  const GAME_KEY = "shahLocalGame_v1";

  function speedFactor() {
    try {
      const value = parseFloat(localStorage.getItem("shahSpeed") || "1");
      return Number.isFinite(value) && value > 0 ? value : 1;
    } catch {
      return 1;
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
    const cards = board.filter((c) => number(c) > 0);
    const results = [];
    function find(start, remaining, selected) {
      if (remaining === 0) {
        results.push(selected);
        return;
      }
      for (let i = start; i < cards.length; i++) {
        const val = number(cards[i]);
        if (val <= remaining) {
          find(i + 1, remaining - val, selected.concat(cards[i]));
        }
      }
    }
    find(0, need, []);
    return results;
  }

  function cardPoints(cards) {
    let score = 0;
    for (const c of cards) {
      const r = rank(c);
      if (r === "A" || r === "J") score += 1;
      if (c === "2C") score += 2;
      if (c === "TD") score += 3;
    }
    return score;
  }

  function clubs(cards) {
    let n = 0;
    for (const c of cards) if (c[1] === "C") n++;
    return n;
  }

  function team(seat) {
    return seat % 2;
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

  function cleanName(name) {
    const s = String(name || "").trim();
    return s.slice(0, 18) || "بازیکن";
  }

  function loadProfile() {
    try {
      const raw = localStorage.getItem(PROFILE_KEY);
      if (raw) return JSON.parse(raw);
    } catch {}
    return null;
  }

  function saveProfileData(p) {
    try {
      localStorage.setItem(PROFILE_KEY, JSON.stringify(p));
    } catch {}
    return p;
  }

  function loadGame() {
    try {
      const raw = localStorage.getItem(GAME_KEY);
      if (raw) return JSON.parse(raw);
    } catch {}
    return null;
  }

  function saveGameData(g) {
    if (!g) {
      try {
        localStorage.removeItem(GAME_KEY);
      } catch {}
      return;
    }
    g.version = (g.version || 0) + 1;
    g.updated = nowSec();
    try {
      localStorage.setItem(GAME_KEY, JSON.stringify(g));
    } catch {}
  }

  function getPlayerInfo(pid, prof) {
    if (String(pid).startsWith("BOT")) {
      return {
        name: "کامپیوتر " + String(pid).slice(3),
        avatar: 5,
        wins: 0,
        losses: 0,
      };
    }
    return prof || { name: "بازیکن", avatar: 0, wins: 0, losses: 0 };
  }

  function deal(game) {
    const n = game.count;
    for (let r = 0; r < 4; r++) {
      for (let i = 0; i < n; i++) {
        const seat = (game.dealer + 1 + i) % n;
        if (game.deck.length) {
          game.hands[seat].push(game.deck.pop());
        }
      }
    }
    game.phase += 1;
  }

  function canSur(game, card, t) {
    const lastPhase = Math.floor(12 / game.count);
    if (rank(card) === "J") return false;
    if (game.score[t] >= SUR_LIMIT) return false;
    if (NO_SUR_LAST_HAND && game.phase === lastPhase) return false;
    return true;
  }

  function startRound(game) {
    const n = game.count;
    const deck = [];
    for (const s of SUITS) {
      for (const r of RANKS) deck.push(r + s);
    }
    shuffle(deck);

    game.deck = deck;
    game.hands = Array.from({ length: n }, () => []);
    game.board = [];
    game.taken = [[], []];
    game.sur = [0, 0];
    game.last = null;
    game.phase = 0;
    game.round = (game.round || 0) + 1;
    game.turn = (game.dealer + 1) % n;
    game.status = "playing";
    game.ready = [];
    game.report = null;
    game.winner = null;

    deal(game);

    const rejected = [];
    while (game.board.length < 4 && deck.length) {
      const card = deck.pop();
      if (rank(card) === "J") rejected.push(card);
      else game.board.push(card);
    }
    deck.push(...rejected);
    shuffle(deck);

    game.message = "دور جدید آغاز شد";
    game.deadline = nowSec() + TURN_SECONDS;
    game.bot_at = nowSec() + 0.9 * speedFactor();
    game.move = (game.move || 0) + 1;
    game.event = { type: "deal", id: game.move };
  }

  function endRound(game, prof) {
    if (game.last !== null && game.last !== undefined) {
      game.taken[game.last].push(...game.board);
      game.board = [];
    }
    const report = [];
    for (let t = 0; t < 2; t++) {
      const cards = game.taken[t];
      const aces = cards.filter((c) => rank(c) === "A").length;
      const jacks = cards.filter((c) => rank(c) === "J").length;
      const two = cards.includes("2C") ? 2 : 0;
      const ten = cards.includes("TD") ? 3 : 0;
      const clubCount = clubs(cards);
      const bonus = clubCount >= 7 ? 7 : 0;
      const sur = game.sur[t] * SUR_VALUE;
      const total = aces + jacks + two + ten + bonus + sur;
      game.score[t] += total;
      report.push({ aces, jacks, two, ten, clubs: clubCount, bonus, sur, total });
    }
    game.report = report;
    game.dealer = (game.dealer + 1) % game.count;
    game.deadline = 0;

    const a = game.score[0];
    const b = game.score[1];
    if (Math.max(a, b) >= TARGET && a !== b) {
      const winner = a > b ? 0 : 1;
      game.winner = winner;
      game.status = "finished";
      game.message = "🏆 بازی به پایان رسید";
      if (prof) {
        if (winner === 0) prof.wins = (prof.wins || 0) + 1;
        else prof.losses = (prof.losses || 0) + 1;
        saveProfileData(prof);
      }
    } else {
      game.status = "result";
      game.message = "دور به پایان رسید";
    }
  }

  function sameSet(a, b) {
    if (a.length !== b.length) return false;
    const s = new Set(a);
    return b.every((x) => s.has(x));
  }

  function playCard(game, seat, card, selected, prof) {
    if (game.status !== "playing") throw new Error("بازی فعال نیست");
    if (seat !== game.turn) throw new Error("نوبت شما نیست");
    if (!game.hands[seat].includes(card)) throw new Error("این کارت در دست شما نیست");
    if (!Array.isArray(selected)) throw new Error("انتخاب نامعتبر");
    if (new Set(selected).size !== selected.length) throw new Error("انتخاب تکراری");
    if (!selected.every((c) => game.board.includes(c))) throw new Error("کارت انتخابی روی زمین نیست");

    const valid = options(card, game.board);
    if (valid.length) {
      if (!valid.some((combo) => sameSet(combo, selected))) {
        throw new Error("ترکیب انتخابی صحیح نیست");
      }
    } else if (selected.length) {
      throw new Error("امکان برداشت وجود ندارد");
    }

    const previousBoard = game.board.slice();
    const hIdx = game.hands[seat].indexOf(card);
    game.hands[seat].splice(hIdx, 1);

    const t = team(seat);
    const pName = getPlayerInfo(game.players[seat], prof).name;
    let effect = "drop";

    if (selected.length) {
      for (const c of selected) {
        const bi = game.board.indexOf(c);
        if (bi !== -1) game.board.splice(bi, 1);
      }
      game.taken[t].push(...selected, card);
      game.last = t;
      game.message = pName + "، " + selected.length + " کارت برداشت";
      effect = "take";

      if (game.board.length === 0 && canSur(game, card, t)) {
        if (CANCEL_SUR && game.sur[1 - t] > 0) {
          game.sur[1 - t] -= 1;
          game.message = "🔥 سور حریف خنثی شد!";
        } else {
          game.sur[t] += 1;
          game.message = "🔥 سور! " + pName;
        }
        effect = "sur";
      }
    } else {
      game.board.push(card);
      game.message = pName + " یک کارت روی زمین گذاشت";
    }

    game.turn = (seat + 1) % game.count;
    game.move = (game.move || 0) + 1;
    game.event = {
      type: effect,
      seat,
      card,
      selected: selected.slice(),
      id: game.move,
      name: pName,
      round: game.round,
      phase: game.phase,
      before: previousBoard,
      after: game.board.slice(),
      message: game.message,
    };

    const anyCardsLeft = game.hands.some((h) => h.length > 0);
    if (!anyCardsLeft) {
      if (game.deck.length) {
        deal(game);
        game.message += " — پخش کارت جدید";
        game.event.deal = true;
      } else {
        endRound(game, prof);
      }
    }

    if (game.status === "playing") {
      game.deadline = nowSec() + TURN_SECONDS;
    }
    game.bot_at = nowSec() + (0.85 + Math.random() * 0.55) * speedFactor();
    saveGameData(game);
  }

  function computerMove(game, level, prof) {
    if (game.status !== "playing") return;
    const seat = game.turn;
    const t = team(seat);
    const board = game.board;
    let best = null;

    for (const card of game.hands[seat]) {
      let choices = options(card, board);
      if (!choices.length) choices = [[]];

      for (const selected of choices) {
        let value = Math.random();
        if (selected.length) {
          const gained = selected.concat(card);
          value += selected.length * 2;
          value += cardPoints(gained) * 9;
          value += clubs(gained) * 4;
          if (selected.length === board.length && canSur(game, card, t)) {
            value += 45;
          }
          if (rank(card) === "J") value -= 3;
          if (level === "hard") {
            const before = clubs(game.taken[t]);
            const after = before + clubs(gained);
            if (before < 7 && after >= 7) value += 35;
            const left = board.filter((c) => !selected.includes(c));
            if (
              left.length &&
              left.every((c) => number(c) > 0) &&
              left.reduce((s, c) => s + number(c), 0) <= 10
            ) {
              value -= 8;
            }
          }
        } else {
          value -= cardPoints([card]) * 8;
          if (card[1] === "C") value -= 3;
          if (rank(card) === "J") value -= 6;
        }
        if (level === "easy") value = Math.random() * 5 + (selected.length ? 2 : 0);
        if (!best || value > best.value) {
          best = { value, card, selected };
        }
      }
    }

    if (best) {
      playCard(game, seat, best.card, best.selected, prof);
    }
  }

  function liveScore(game, t) {
    const cards = game.taken[t];
    const aces = cards.filter((c) => rank(c) === "A").length;
    const jacks = cards.filter((c) => rank(c) === "J").length;
    const two = cards.includes("2C") ? 2 : 0;
    const ten = cards.includes("TD") ? 3 : 0;
    const clubCount = clubs(cards);
    const bonus = clubCount >= 7 ? 7 : 0;
    const sur = game.sur[t] * SUR_VALUE;
    const current = aces + jacks + two + ten + bonus + sur;
    const confirmed = game.score[t];
    const total = game.status === "playing" ? confirmed + current : confirmed;
    return { aces, jacks, two, ten, clubCount, bonus, sur, current, confirmed, total };
  }

  function tickGame(game, prof) {
    if (!game || game.status !== "playing") return;
    const seat = game.turn;
    const pid = game.players[seat];
    const now = nowSec();
    if (String(pid).startsWith("BOT")) {
      if (now >= (game.bot_at || 0)) {
        computerMove(game, game.difficulty || "medium", prof);
      }
    } else if (game.deadline && now >= game.deadline) {
      computerMove(game, "easy", prof);
    }
  }

  function buildState(game, prof) {
    const seat = 0;
    const t = team(seat);
    const possible = {};
    if (game.status === "playing" && game.turn === seat) {
      for (const c of game.hands[seat]) {
        possible[c] = options(c, game.board);
      }
    }
    return {
      code: game.code,
      count: game.count,
      players: game.players.map((pid) => getPlayerInfo(pid, prof)),
      me: seat,
      team: t,
      hand: game.hands[seat],
      handCounts: game.hands.map((h) => h.length),
      board: game.board,
      score: game.score,
      sur: game.sur,
      clubs: [clubs(game.taken[0]), clubs(game.taken[1])],
      taken: [game.taken[0].length, game.taken[1].length],
      turn: game.turn,
      phase: game.phase,
      round: game.round,
      deck: game.deck.length,
      status: game.status,
      message: game.message,
      choices: possible,
      history: [],
      live: [liveScore(game, 0), liveScore(game, 1)],
      target: TARGET,
      winner: game.winner,
      report: game.report,
      chat: game.chat || [],
      seconds: Math.max(0, (game.deadline || 0) - nowSec()),
      ready: (game.ready || []).includes(seat),
      move: game.move || 0,
      version: game.version || 0,
      event: game.event || null,
    };
  }

  function makeLocalGame(count, difficulty, prof) {
    const players = ["ME"];
    for (let i = 1; i < count; i++) players.push("BOT" + i);
    const game = {
      code: "LOCAL",
      count,
      difficulty: difficulty || "medium",
      mode: "bot",
      ranked: false,
      players,
      score: [0, 0],
      dealer: Math.floor(Math.random() * count),
      round: 0,
      version: 0,
      move: 0,
      status: "playing",
      hands: Array.from({ length: count }, () => []),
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
      message: "بازی آفلاین شروع شد",
      event: null,
      deadline: 0,
      bot_at: 0,
      updated: nowSec(),
    };
    startRound(game);
    saveGameData(game);
    return game;
  }

  window.localShahBargApi = async function (action, data) {
    let prof = loadProfile();

    if (action === "register") {
      prof = {
        name: cleanName(data.name),
        avatar: Math.max(0, Math.min(7, parseInt(data.avatar || 0, 10) || 0)),
        wins: 0,
        losses: 0,
      };
      saveProfileData(prof);
      return { token: "LOCAL_OFFLINE_TOKEN", profile: prof };
    }

    if (!prof) {
      prof = { name: "بازیکن", avatar: 0, wins: 0, losses: 0 };
      saveProfileData(prof);
    }

    if (action === "profile") return prof;

    if (action === "edit") {
      prof.name = cleanName(data.name);
      prof.avatar = Math.max(0, Math.min(7, parseInt(data.avatar || 0, 10) || 0));
      saveProfileData(prof);
      return prof;
    }

    if (action === "ranking") {
      return {
        ranking: prof.wins + prof.losses > 0 ? [prof] : [],
      };
    }

    if (action === "bot") {
      const count = Number(data.count) === 4 ? 4 : 2;
      const g = makeLocalGame(count, data.difficulty || "medium", prof);
      return { room: g.code };
    }

    if (action === "create" || action === "match" || action === "join") {
      throw new Error("برای بازی آنلاین ۲ گوشی، آدرس سرور را در ⚙️ تنظیمات وارد کنید. برای بازی آفلاین روی «🤖 بازی با کامپیوتر» بزنید.");
    }

    const game = loadGame();
    if (!game) throw new Error("اتاق پیدا نشد");

    if (action === "state") {
      tickGame(game, prof);
      return buildState(game, prof);
    }

    if (action === "play") {
      if (data.move !== game.move) throw new Error("وضعیت بازی تغییر کرده است");
      playCard(game, 0, data.card, data.selected || [], prof);
      return { ok: true };
    }

    if (action === "next") {
      if (game.status !== "result") throw new Error("دور بعد قابل شروع نیست");
      startRound(game);
      saveGameData(game);
      return { ok: true };
    }

    if (action === "chat") {
      const text = String(data.text || "").trim().slice(0, 100);
      if (!text) throw new Error("پیام خالی است");
      game.chat = (game.chat || []).concat({ name: prof.name, text, seat: 0 }).slice(-30);
      saveGameData(game);
      return { ok: true };
    }

    if (action === "leave") {
      saveGameData(null);
      return { ok: true };
    }

    throw new Error("درخواست نامعتبر");
  };
})();
