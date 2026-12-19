import os
import json
import time
import random
import secrets
import sqlite3
import threading
import hashlib
from pathlib import Path
from pasur import options, number, rank, card_points, clubs, SUITS, RANKS, HTML
BASE = Path(os.environ["SHAHBARG_HOME"])
DATABASE = BASE / 'shahbarg.db'
TURN_SECONDS = 30
TARGET = 62
SUR_VALUE = 5
SUR_LIMIT = 50
NO_SUR_LAST_HAND = True
CANCEL_SUR = True
LOCK = threading.RLock()
DB = sqlite3.connect(DATABASE, check_same_thread=False)
DB.execute('PRAGMA journal_mode=WAL')
DB.execute('PRAGMA foreign_keys=ON')
DB.executescript('\nCREATE TABLE IF NOT EXISTS players(\n    id TEXT PRIMARY KEY,\n    name TEXT NOT NULL,\n    avatar INTEGER NOT NULL,\n    wins INTEGER DEFAULT 0,\n    losses INTEGER DEFAULT 0\n);\n\nCREATE TABLE IF NOT EXISTS rooms(\n    code TEXT PRIMARY KEY,\n    data TEXT NOT NULL\n);\n')
DB.commit()
ROOMS = {}

def load_rooms():
    rows = DB.execute('SELECT code,data FROM rooms').fetchall()
    for code, raw in rows:
        try:
            game = json.loads(raw)
            if game.get('status') == 'playing':
                game['deadline'] = time.time() + TURN_SECONDS
                game['bot_at'] = time.time() + 2
            ROOMS[code] = game
        except (ValueError, TypeError) as error:
            print('Room load error:', code, error)
load_rooms()

def save(game):
    game['version'] += 1
    game['updated'] = time.time()
    raw = json.dumps(dict(game, event=None, history=[]), ensure_ascii=False)
    DB.execute('\n        INSERT OR REPLACE INTO rooms(code,data)\n        VALUES(?,?)\n        ', (game['code'], raw))
    DB.commit()

def identity(token):
    return hashlib.sha256(token.encode('utf-8')).hexdigest()

def clean_name(name):
    name = str(name).strip()
    name = ''.join((c for c in name if c.isprintable()))
    return name[:18] or 'بازیکن'

def profile(pid):
    row = DB.execute('\n        SELECT name,avatar,wins,losses\n        FROM players\n        WHERE id=?\n        ', (pid,)).fetchone()
    if not row:
        raise ValueError('پروفایل پیدا نشد')
    return {'name': row[0], 'avatar': row[1], 'wins': row[2], 'losses': row[3]}

def make_profile(name, avatar):
    token = secrets.token_hex(32)
    pid = identity(token)
    DB.execute('\n        INSERT INTO players(\n            id,name,avatar,wins,losses\n        )\n        VALUES(?,?,?,?,?)\n        ', (pid, name, avatar, 0, 0))
    DB.commit()
    return {'token': token, 'profile': profile(pid)}

def player_info(pid):
    if pid.startswith('BOT'):
        return {'name': 'کامپیوتر ' + pid[3:], 'avatar': 5, 'wins': 0, 'losses': 0}
    return profile(pid)

def team(seat):
    return seat % 2

def generate_room_code():
    while True:
        code = str(100000 + secrets.randbelow(900000))
        if code not in ROOMS:
            return code

def create_game(pid, count, mode, difficulty):
    code = generate_room_code()
    game = {'code': code, 'count': count, 'mode': mode, 'difficulty': difficulty, 'players': [pid], 'hands': [[] for _ in range(count)], 'deck': [], 'board': [], 'taken': [[], []], 'score': [0, 0], 'sur': [0, 0], 'dealer': random.randrange(count), 'turn': 0, 'phase': 0, 'round': 0, 'last': None, 'status': 'waiting', 'message': 'منتظر ورود سایر بازیکنان...', 'winner': None, 'report': None, 'deadline': 0, 'bot_at': 0, 'version': 0, 'move': 0, 'chat': [], 'last_chat': {}, 'ready': [], 'created': time.time(), 'updated': time.time(), 'event': None, 'history': [], 'ranked': mode != 'bot'}
    ROOMS[code] = game
    if mode == 'bot':
        for i in range(1, count):
            game['players'].append('BOT' + str(i))
        start_round(game)
    save(game)
    return game

def join_game(game, pid):
    if pid in game['players']:
        return
    if game['status'] != 'waiting':
        raise ValueError('بازی شروع شده است')
    if len(game['players']) >= game['count']:
        raise ValueError('ظرفیت اتاق تکمیل است')
    game['players'].append(pid)
    game['message'] = player_info(pid)['name'] + ' وارد اتاق شد'
    if len(game['players']) == game['count']:
        start_round(game)
    save(game)

def active_room(pid):
    for game in ROOMS.values():
        if pid in game['players'] and game['status'] in ('waiting', 'playing', 'result'):
            return game
    return None

def deal(game):
    n = game['count']
    needed = n * 4
    if len(game['deck']) < needed:
        raise ValueError('تعداد کارت\u200cهای دسته کافی نیست')
    for _ in range(4):
        for i in range(n):
            seat = (game['dealer'] + 1 + i) % n
            card = game['deck'].pop()
            game['hands'][seat].append(card)
    game['phase'] += 1

def start_round(game):
    n = game['count']
    deck = [r + s for s in SUITS for r in RANKS]
    random.SystemRandom().shuffle(deck)
    game['deck'] = deck
    game['hands'] = [[] for _ in range(n)]
    game['board'] = []
    game['taken'] = [[], []]
    game['sur'] = [0, 0]
    game['last'] = None
    game['phase'] = 0
    game['round'] += 1
    game['turn'] = (game['dealer'] + 1) % n
    game['status'] = 'playing'
    game['ready'] = []
    game['report'] = None
    game['winner'] = None
    deal(game)
    rejected = []
    while len(game['board']) < 4:
        card = deck.pop()
        if rank(card) == 'J':
            rejected.append(card)
        else:
            game['board'].append(card)
    deck.extend(rejected)
    random.SystemRandom().shuffle(deck)
    game['message'] = 'دور جدید آغاز شد'
    game['deadline'] = time.time() + TURN_SECONDS
    game['bot_at'] = time.time() + 1.5
    game['move'] += 1
    game['event'] = {'type': 'deal', 'id': game['move']}

def can_sur(game, card, t):
    last_phase = 12 // game['count']
    if rank(card) == 'J':
        return False
    if game['score'][t] >= SUR_LIMIT:
        return False
    if NO_SUR_LAST_HAND and game['phase'] == last_phase:
        return False
    return True

def end_round(game):
    if game['last'] is not None:
        t = game['last']
        game['taken'][t].extend(game['board'])
        game['board'] = []
    report = []
    for t in range(2):
        cards = game['taken'][t]
        aces = sum((rank(c) == 'A' for c in cards))
        jacks = sum((rank(c) == 'J' for c in cards))
        two = 2 if '2C' in cards else 0
        ten = 3 if 'TD' in cards else 0
        club_count = clubs(cards)
        club_score = 7 if club_count >= 7 else 0
        sur_score = game['sur'][t] * SUR_VALUE
        total = aces + jacks + two + ten + club_score + sur_score
        game['score'][t] += total
        report.append({'aces': aces, 'jacks': jacks, 'two': two, 'ten': ten, 'clubs': club_count, 'bonus': club_score, 'sur': sur_score, 'total': total})
    game['report'] = report
    game['dealer'] = (game['dealer'] + 1) % game['count']
    game['deadline'] = 0
    a, b = game['score']
    if max(a, b) >= TARGET and a != b:
        winner = 0 if a > b else 1
        game['winner'] = winner
        game['status'] = 'finished'
        game['message'] = '🏆 بازی به پایان رسید'
        if game.get('ranked', game['mode'] != 'bot'):
            for i, pid in enumerate(game['players']):
                if pid.startswith('BOT'):
                    continue
                if team(i) == winner:
                    DB.execute('\n                        UPDATE players\n                        SET wins=wins+1\n                        WHERE id=?\n                        ', (pid,))
                else:
                    DB.execute('\n                        UPDATE players\n                        SET losses=losses+1\n                        WHERE id=?\n                        ', (pid,))
    else:
        game['status'] = 'result'
        game['message'] = 'دور به پایان رسید'

def play(game, seat, card, selected):
    if game['status'] != 'playing':
        raise ValueError('بازی فعال نیست')
    if seat != game['turn']:
        raise ValueError('نوبت شما نیست')
    if not isinstance(card, str):
        raise ValueError('کارت نامعتبر است')
    if card not in game['hands'][seat]:
        raise ValueError('این کارت در دست شما نیست')
    if not isinstance(selected, list):
        raise ValueError('انتخاب نامعتبر')
    if not all((isinstance(c, str) for c in selected)):
        raise ValueError('کارت نامعتبر')
    if len(selected) != len(set(selected)):
        raise ValueError('انتخاب تکراری')
    if not all((c in game['board'] for c in selected)):
        raise ValueError('کارت انتخابی روی زمین نیست')
    valid = options(card, game['board'])
    if valid:
        if not any((set(x) == set(selected) for x in valid)):
            raise ValueError('ترکیب انتخابی صحیح نیست')
    elif selected:
        raise ValueError('امکان برداشت وجود ندارد')
    previous_board = list(game['board'])
    game['hands'][seat].remove(card)
    t = team(seat)
    name = player_info(game['players'][seat])['name']
    effect = 'drop'
    if selected:
        for c in selected:
            game['board'].remove(c)
        game['taken'][t].extend(selected + [card])
        game['last'] = t
        game['message'] = name + '، ' + str(len(selected)) + ' کارت برداشت'
        effect = 'take'
        if not game['board'] and can_sur(game, card, t):
            if CANCEL_SUR and game['sur'][1 - t] > 0:
                game['sur'][1 - t] -= 1
                game['message'] = '🔥 سور حریف خنثی شد!'
            else:
                game['sur'][t] += 1
                game['message'] = '🔥 سور! ' + name
            effect = 'sur'
    else:
        game['board'].append(card)
        game['message'] = name + ' یک کارت روی زمین گذاشت'
    game['turn'] = (seat + 1) % game['count']
    game['move'] += 1
    game['event'] = {'type': effect, 'seat': seat, 'card': card, 'selected': list(selected), 'id': game['move']}
    game['event']['name'] = name
    game['event']['round'] = game['round']
    game['event']['phase'] = game['phase']
    game['event']['before'] = previous_board
    game['event']['after'] = list(game['board'])
    game['event']['message'] = game['message']
    game.pop('history', None)
    if not any(game['hands']):
        if game['deck']:
            deal(game)
            game['message'] += ' — پخش کارت جدید'
            game['event']['deal'] = True
        else:
            end_round(game)
    if game['status'] == 'playing':
        game['deadline'] = time.time() + TURN_SECONDS
    game['bot_at'] = time.time() + random.uniform(1.8, 2.8)
    save(game)

def computer_move(game, level):
    if game['status'] != 'playing':
        return
    seat = game['turn']
    t = team(seat)
    board = game['board']
    moves = []
    for card in game['hands'][seat]:
        choices = options(card, board)
        if not choices:
            choices = [[]]
        for selected in choices:
            value = random.random()
            if selected:
                gained = selected + [card]
                value += len(selected) * 2
                value += card_points(gained) * 9
                value += clubs(gained) * 4
                if len(selected) == len(board):
                    if can_sur(game, card, t):
                        value += 45
                if rank(card) == 'J':
                    value -= 3
                if level == 'hard':
                    before = clubs(game['taken'][t])
                    after = before + clubs(gained)
                    if before < 7 <= after:
                        value += 35
                    left = [c for c in board if c not in selected]
                    if left and all((number(c) for c in left)) and (sum((number(c) for c in left)) <= 10):
                        value -= 12
                    if 'TD' in selected:
                        value += 8
                    if '2C' in selected:
                        value += 6
            else:
                value -= card_points([card]) * 10
                if card[1] == 'C':
                    value -= 5
                if rank(card) == 'J':
                    value -= 7
                if level == 'hard':
                    future = board + [card]
                    if all((number(c) for c in future)) and sum((number(c) for c in future)) <= 10:
                        value -= 18
            moves.append((value, card, selected))
    if not moves:
        return
    if level == 'easy':
        _, card, selected = random.choice(moves)
    elif level == 'medium':
        if random.random() < 0.2:
            _, card, selected = random.choice(moves)
        else:
            _, card, selected = max(moves, key=lambda x: x[0])
    else:
        _, card, selected = max(moves, key=lambda x: x[0])
    play(game, seat, card, selected)

def tick():
    while True:
        time.sleep(0.35)
        with LOCK:
            for game in list(ROOMS.values()):
                try:
                    if game['status'] != 'playing':
                        continue
                    seat = game['turn']
                    pid = game['players'][seat]
                    now = time.time()
                    if pid.startswith('BOT'):
                        if now >= game['bot_at']:
                            computer_move(game, game['difficulty'])
                    elif now >= game['deadline']:
                        computer_move(game, 'easy')
                except Exception as error:
                    print('Game update error:', game.get('code'), error)

def live_score(game, t):
    cards = game['taken'][t]
    aces = sum((rank(c) == 'A' for c in cards))
    jacks = sum((rank(c) == 'J' for c in cards))
    two = 2 if '2C' in cards else 0
    ten = 3 if 'TD' in cards else 0
    club_count = clubs(cards)
    bonus = 7 if club_count >= 7 else 0
    sur = game['sur'][t] * SUR_VALUE
    current = aces + jacks + two + ten + bonus + sur
    confirmed = game['score'][t]
    if game['status'] == 'playing':
        total = confirmed + current
    else:
        total = confirmed
    return {'aces': aces, 'jacks': jacks, 'two': two, 'ten': ten, 'clubCount': club_count, 'bonus': bonus, 'sur': sur, 'current': current, 'confirmed': confirmed, 'total': total}

def get_state(game, pid):
    seat = game['players'].index(pid)
    t = team(seat)
    possible = {}
    if game['status'] == 'playing' and game['turn'] == seat:
        possible = {c: options(c, game['board']) for c in game['hands'][seat]}
    return {'code': game['code'], 'count': game['count'], 'players': [player_info(p) for p in game['players']], 'me': seat, 'team': t, 'hand': game['hands'][seat], 'handCounts': [len(h) for h in game['hands']], 'board': game['board'], 'score': game['score'], 'sur': game['sur'], 'clubs': [clubs(cards) for cards in game['taken']], 'taken': [len(cards) for cards in game['taken']], 'turn': game['turn'], 'phase': game['phase'], 'round': game['round'], 'deck': len(game['deck']), 'status': game['status'], 'message': game['message'], 'choices': possible, 'history': [], 'live': [live_score(game, 0), live_score(game, 1)], 'target': TARGET, 'winner': game['winner'], 'report': game['report'], 'chat': game['chat'], 'seconds': max(0, game['deadline'] - time.time()), 'ready': seat in game['ready'], 'move': game['move'], 'version': game['version'], 'event': game['event']}

def process(data):
    action = data.get('action')
    if action == 'register':
        name = clean_name(data.get('name', ''))
        avatar = max(0, min(7, int(data.get('avatar', 0))))
        return make_profile(name, avatar)
    token = data.get('token', '')
    if not isinstance(token, str) or len(token) != 64:
        raise ValueError('نشست نامعتبر')
    pid = identity(token)
    user = profile(pid)
    if action == 'profile':
        return user
    if action == 'edit':
        name = clean_name(data.get('name', ''))
        avatar = max(0, min(7, int(data.get('avatar', 0))))
        DB.execute('\n            UPDATE players\n            SET name=?,avatar=?\n            WHERE id=?\n            ', (name, avatar, pid))
        DB.commit()
        game = active_room(pid)
        if game:
            save(game)
        return profile(pid)
    if action == 'ranking':
        rows = DB.execute('\n            SELECT\n                name,\n                avatar,\n                wins,\n                losses\n            FROM players\n            WHERE wins + losses > 0\n            ORDER BY wins DESC,losses ASC\n            LIMIT 30\n        ').fetchall()
        return {'ranking': [{'name': row[0], 'avatar': row[1], 'wins': row[2], 'losses': row[3]} for row in rows]}
    if action in ('create', 'match', 'bot'):
        count = int(data.get('count', 2))
        if count not in (2, 4):
            raise ValueError('تعداد بازیکن نامعتبر')
        difficulty = data.get('difficulty', 'medium')
        if difficulty not in ('easy', 'medium', 'hard'):
            difficulty = 'medium'
        existing = active_room(pid)
        if existing:
            return {'room': existing['code']}
        if action == 'match':
            available = [game for game in ROOMS.values() if game['mode'] == 'match' and game['status'] == 'waiting' and (game['count'] == count) and (len(game['players']) < count)]
            if available:
                available.sort(key=lambda g: g['created'])
                game = available[0]
                join_game(game, pid)
                return {'room': game['code']}
        game = create_game(pid, count, action, difficulty)
        return {'room': game['code']}
    code = str(data.get('room', ''))
    game = ROOMS.get(code)
    if not game:
        raise ValueError('اتاق پیدا نشد')
    if action == 'join':
        existing = active_room(pid)
        if existing and existing['code'] != code:
            raise ValueError('ابتدا از بازی قبلی خارج شوید')
        join_game(game, pid)
        return {'room': code}
    if pid not in game['players']:
        raise ValueError('عضو اتاق نیستید')
    seat = game['players'].index(pid)
    if action == 'state':
        return get_state(game, pid)
    if action == 'play':
        if data.get('move') != game['move']:
            raise ValueError('وضعیت بازی تغییر کرده است')
        if game['status'] == 'playing' and time.time() >= game['deadline']:
            raise ValueError('زمان حرکت تمام شده است')
        play(game, seat, data.get('card'), data.get('selected', []))
        return {'ok': True}
    if action == 'chat':
        message = str(data.get('text', '')).strip()[:100]
        if not message:
            raise ValueError('پیام خالی است')
        now = time.time()
        last = game.setdefault('last_chat', {})
        if now - last.get(str(seat), 0) < 1:
            raise ValueError('کمی صبر کنید')
        last[str(seat)] = now
        game['chat'].append({'name': user['name'], 'text': message, 'seat': seat})
        game['chat'] = game['chat'][-30:]
        save(game)
        return {'ok': True}
    if action == 'next':
        if game['status'] != 'result':
            raise ValueError('دور بعد قابل شروع نیست')
        if seat not in game['ready']:
            game['ready'].append(seat)
        humans = [i for i, p in enumerate(game['players']) if not p.startswith('BOT')]
        if all((i in game['ready'] for i in humans)):
            start_round(game)
        save(game)
        return {'ok': True}
    if action == 'leave':
        if game['status'] == 'waiting':
            game['players'].remove(pid)
            game['message'] = user['name'] + ' از اتاق خارج شد'
            if not game['players']:
                game['status'] = 'closed'
        elif game['status'] in ('playing', 'result'):
            game['players'][seat] = 'BOT' + str(seat + 1)
            game['ranked'] = False
            game['message'] = user['name'] + ' خارج شد؛ ' + 'کامپیوتر جایگزین شد'
            game['bot_at'] = time.time() + 1.8
            if all((p.startswith('BOT') for p in game['players'])):
                game['status'] = 'closed'
            if game['status'] == 'result':
                remaining = [i for i, p in enumerate(game['players']) if not p.startswith('BOT')]
                if remaining and all((i in game['ready'] for i in remaining)):
                    start_round(game)
        save(game)
        return {'ok': True}
    raise ValueError('درخواست نامعتبر')
